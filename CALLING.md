# Calling

Peer-to-peer voice and video calls between connected identities. Media is WebRTC and goes device to device;
signalling rides odin-core Live Relay. This file is the architecture record for all slices.

## Layers

```
UI            calling/CallHost, CallScreens, CallActionButtons, CallLabScreen, CallEventBubble   (homebase-chat commonMain)
Desktop UI    calling/CallWindowModel (one shared CallViewModel), core DesktopCallWindow, desktopApp CallWindow   (own OS window)
Service       services/calling/CallService         one CallController per signed-in identity
Controller    services/calling/CallController      single inbox loop; owns engine, timers, buffered ICE
State machine services/calling/CallStateMachine    pure reducer: (state, event) -> (state, effects)
Seams         CallSignaling, CallEngine            interfaces; LoopbackSignaling + FakeCallEngine are test/lab only
Signalling    LiveRelayCallSignaling               CallSignal <-> LiveRelay blob, push metadata, channel keys
Engines       WebRtcKmpCallEngine (Android, iOS)   webrtcKmpMain source set shared by androidMain + appleMain
              WebRtcJavaCallEngine (desktop JVM)   webrtc-java
Platform glue AndroidCallCoordinator (FCM, Telecom, full-screen notification, foreground service)
              AppleCallCoordinator + CallKitManager.swift (PushKit, CallKit, PiP)
              DesktopCallCoordinator + DesktopCallRingSink (notification, focus, ring tone)
```

`CallService` is a Koin `single`. It tracks the active credentials and builds a new `CallController` whenever the
identity changes. The UI, the push receivers and the CallKit/Telecom glue all call the same instance, so there is
exactly one state machine, one busy check and one answer path.

`platformCallEngineFactory()` is null on wasmJs. `CallService.available` is then false and every entry point
(header buttons, call host, push glue) hides itself: calling fails closed. The fake engine and loopback are never
bound in DI; the Call lab (Developer menu) builds its own private pair.

## Signalling contract (odin-core Live Relay)

Every signal is one `POST /api/v2/live-relay` with `{channelKey, recipients, blob, push?}`.

- **channelKey**: `CallChannel.keyFor(odinId)`, a name-based UUID of `homebase-call-v1:<odinId lowercase>`.
  A signal addressed to X always travels on X's key; each device only listens on its own key, so a callee needs
  nothing but its own identity to receive an offer. `LiveRelayCallSignaling.incoming` drops every other channel
  (live location uses its own constant key).
- **blob**: base64 of the `CallSignal` JSON (`offer`, `ringing`, `answer`, `ice`, `hangup`, `restart`,
  `restart_answer`). `CallSignal.Ringing` is the callee's "my phone is ringing" ack, unrelated to push kind `ring`.
- **push**: the first `Offer` (seq 0) carries `{kind: ring, typeId: RING_TYPE_ID, tagId: callId, unEncryptedMessage: "<name> is calling"}`.
  A caller-side `Hangup` with reason `Cancelled`, `Missed`, `AnsweredElsewhere` or `DeclinedElsewhere` carries
  `kind: hangup` with the same `tagId` and `HANGUP_TYPE_ID`. Ring and hangup use distinct typeIds (defined once, in
  `CallPushRouter`, which also routes the delivered push by typeId because the payload has no `kind`).
  Everything else (re-published offers, answer, ICE, ringing, declined, normal hangup, glare yield, restart) is sent without a push.
- **last blob wins**: odin-core keeps only the LAST blob per sender per app and flushes it when a socket (re)connects.
  While a call is unanswered every blob the caller sends must therefore be a complete offer. The caller holds its
  local ICE candidates (`CallEffect.HoldIce`) instead of trickling them and re-publishes the offer with the candidates
  folded into the SDP (`SdpCandidates`), silent, with `seq` 1, 2, ... (debounced by `OFFER_REPUBLISH_MS`). Only when an
  `Answer` selects a device does the caller trickle from then on, first the held candidates the answered offer
  (`Answer.offerSeq`) lacked. Trickled `ice` is cumulative: each post repeats every candidate before it in `candidates`,
  one post at a time off the controller's inbox, so the relay's last blob is complete. A peer whose offer or answer lacks
  `iceBatch` gets one candidate per signal instead. The receiver dedups, and an ICE restart starts a fresh list. A
  second callee device that rings first (`Ringing`) changes nothing; a push-woken device reads the retained offer.
  The callee keeps the newest `seq` for the call it is ringing on and ignores older or equal ones.
- **replay**: the controller remembers the last 32 ended call ids and drops any signal or ring push for them, so a
  replayed offer of a finished call neither rings nor answers `Busy`.
- **receive**: `BackendEvent.LiveRelayReceived` becomes `InboundSignal(senderOdinId, signal, receivedAt)`.
  The state machine rejects offers older than the ring timeout, which also covers the event bus replay.
- A relay refusal (non-2xx) for an `Offer` fails the call with `NoRoute`; ICE is retried with backoff; a hangup is only logged.
- The relay keeps only the last blob per sender, so a late ICE POST would replace a hangup. `IceSender.postUnsent` runs its POST
  `NonCancellable`, so `close()` (which the state machine emits before `SendSignal(hangup)`) waits for the relay's
  acknowledgment before the hangup goes out on a new connection (`CallControllerTest`).
- `LiveRelayCallSignalingTest` decrypts the request body in a ktor MockEngine and asserts the exact JSON shape.

STUN: `deviceHandshakeSuccess.stunUrls` is stored by `StunUrlStore` (created at app start, so a late-created
`CallService` still sees it) and handed to the engine as given. Nothing is parsed or derived (docs/stun.md).
There is no TURN server: callers behind symmetric NAT will fail to connect.

### Signal confidentiality: decision

The blob is visible to the two servers on the path (the sender's own server and the recipient's, over the mTLS
peer connection). It carries SDP, so a hostile relay could swap DTLS fingerprints and sit in the media path.

Decision for v1: **plaintext blob plus a verification code**, not app-level encryption.

- Both identities already trust their own server for everything else in the app, and the peer hop is mTLS to a
  connected identity, matching the Live Relay plan's recommendation (a) for v1.
- There is no existing per-pair symmetric key to encrypt with. The chat stack encrypts through drive keys, not a
  conversation secret the client can reuse for a transient channel. Inventing one would be new key management.
- Mitigation shipped: `CallVerification.code` hashes the two DTLS fingerprints (sorted) into `123 456`. Both ends
  show it as a chip in the call; if the two codes differ the setup was tampered with. It is 20 bits, so it detects
  accidental and lazy tampering but a relay that can grind certificates could match it. Treat it as a speed bump.
- Follow-up when a pair key exists: encrypt `blob` with AES-GCM under that key and bind the fingerprints into the AAD.
  `CallSignalCodec` is the only place that would change.

## State machine

Phases: Idle, Outgoing, Incoming, Connecting, Connected, Reconnecting, Ended(reason). Events carry user actions,
inbound signals, push ring/hangup, timers, media events. Effects are the only side channel.

- **One path for rings.** A ring push before the socket offer starts an `Incoming` call with no SDP
  (`PushRing`). The offer with the same callId fills it in; accepting before the offer arrives sets `acceptPending`
  and answers the moment it lands. A hangup push retracts an unanswered ring.
- **Busy and glare.** A second inbound call is refused with `Busy`; crossed offers between the same pair resolve by
  odin id ordering: the lower id keeps its offer and ignores the peer's, the higher id abandons its own call, sends
  `Hangup(Normal)` for it (no push, so no missed-call alert) and answers the lower id's offer.
- **ICE restart.** `Disconnected` moves to `Reconnecting`, starts the reconnect timer and, on the original caller's
  side only, emits `RestartIce`. The timer ticks every 5 s (`RECONNECT_TICK_MS`) and the call fails with `NoRoute`
  after 30 s (`RECONNECT_TIMEOUT_MS`, 6 attempts): ICE reports the drop about 6 s late and a phone rejoining wifi
  can take 5 s or more before DNS resolves again. The engine's new offer travels as `Restart`, the answer as
  `RestartAnswer`; the caller resends the same unanswered restart offer on each tick and stays `Reconnecting` until a
  `RestartAnswer` arrives (`restartPending`), even if its own link reports up first. A signal that fails to send while
  reconnecting is logged, not fatal. Only the caller drives it so the sides never offer at once.
- **Network change.** While `Connected` or `Reconnecting`, a new default network (`NetworkMonitor.defaultNetworkChanges`,
  debounced `NETWORK_SETTLE_MS`) restarts ICE at once without waiting for `Disconnected`: the caller sends `Restart`,
  the callee sends `RestartRequest`. An unanswered restart offer is resent, not replaced. The phase does not change,
  since the old link may still carry audio while the new one is negotiated. Android and iOS also gather continually
  (`GatherContinually`), so a new interface's candidates trickle without a restart; webrtc-java (desktop) does not
  expose the policy.
- **Thread safety.** All mutable controller state (engine, timers, buffered ICE, SDPs) is touched only on the inbox
  loop. `close()` posts a `Close` command; scope cancellation runs the same teardown in the loop's `finally`. A user
  hangup or decline, or the peer's hangup for the live call, cancels the event in flight first, so an engine call that
  hangs (a native deadlock, a stalled `setRemoteDescription`) cannot keep the call from ending.
- **Other devices of the same user.** Live Relay fans out to connected peer identities (`LiveRelayService.RelayAsync`
  resolves each recipient through the circle network), so a sender does not receive its own relay and a callee
  device cannot tell its siblings it took the call. The caller relays instead: on the first `Answer` it sends
  `Hangup(AnsweredElsewhere)`, and on a `Hangup(Declined)` it sends `Hangup(DeclinedElsewhere)`, both to the callee
  identity with a hangup push. A device still `Incoming` on that callId ends as `AnsweredElsewhere` /
  `DeclinedElsewhere` (CallKit records it as handled elsewhere); the device that answered or declined has already
  moved on and ignores it. A failed relay of either is only logged.

## Call log message (C3)

`MessageContent.CallEvent`, `ChatProtocol.ChatCallEventMessageDataType = 217`, descriptor `CallEventDescriptor`
(`outcome`, `video`, `durationSeconds`, `schemaVersion`; no ids, author or time). The caller writes one message per
call when the machine reaches `Ended` (`callEventFor`): Completed with duration, NoAnswer, Declined, Cancelled, Busy,
Failed. The receiver renders "Missed call" from the envelope author. Older clients show the
`Unknown` chip. Parse failures yield `CallEvent(null)` and an unparseable chip, never `null`.

## Engines

| Target | Engine | Notes |
|---|---|---|
| Android | `webrtc-kmp` 0.125.11 (Google WebRTC M125) | `CallAudioRouter` sets `MODE_IN_COMMUNICATION` and routes earpiece/speaker; video via `SurfaceViewRenderer` |
| iOS | same engine, `RTCMTLVideoView` renderer | `AVAudioSession` PlayAndRecord; voice calls use VoiceChat, video calls VideoChat (`CallAudioProfile`); CallKit owns activation |
| Desktop | `webrtc-java` 0.19.0 + natives for macOS/Windows/Linux | frames converted to `ImageBitmap`; camera/mic capture untested on Windows/Linux |
| Web | none | `platformCallEngineFactory()` is null, calling hidden |

webrtc-kmp has no JVM variant, so Android and Apple share the `webrtcKmpMain` intermediate source set instead of
duplicating the engine. Desktop bundles all five webrtc-java natives (also declared in homebase-core because
desktopApp consumes a repackaged chat jar).

Both engines map native callbacks through `PeerEventMapper` (`MediaEventMappingTest` drives it from a fake peer connection
through real controllers). Both are idempotent on `close()`; the desktop engine serialises native calls with the close lock,
so a late ICE candidate is dropped instead of reaching a disposed connection. Its `onTrack` takes a separate `remoteLock`
instead: it runs on webrtc-java's signaling thread, and `getStats` and `addIceCandidate` block on that thread while
holding the close lock, so sharing it deadlocks (`WebRtcJavaCallEngineLockTest`).

Local self-preview is mirrored only for the user-facing camera (`CameraFacing.mirrorsLocalPreview`), at the renderer: the
Android `SurfaceViewRenderer`, the iOS view transform and the desktop canvas. The transmitted stream is never mirrored.
Android renders on webrtc-kmp's `WebRtc.rootEglBase` (the capturer's GL context) and keys the renderer on the track.
The engine reports its initial audio route (`MediaEvent.RouteChanged`): wired, then Bluetooth, else speaker for video and
earpiece for voice. Android also takes `AUDIOFOCUS_GAIN_TRANSIENT` for the call.

Desktop camera and microphone: macOS prompts on first capture (the JVM permission gate has nothing to ask); the packaged app
needs `NSCameraUsageDescription` and `NSMicrophoneUsageDescription` (Compose `infoPlist` and Conveyor `mac.info-plist`).

Tests: `WebRtcJavaCallEngineTest` runs two real webrtc-java engines over `LoopbackSignaling` through two
`CallController`s, reaches `Connected`, checks both sides compute the same verification code, then hangs up and
exercises a real ICE restart. It also proves the natives load on the host.

### Video send

`SendVideoCap` bounds what a sender puts on the wire: at most 720p30, 300 kbps to 2 Mbps, with MAINTAIN_FRAMERATE
degradation on webrtc-kmp, so libwebrtc's own adaptations lower resolution and never frame rate (webrtc-java has no
degradation preference). Android asks Camera2 for 720p; on iOS webrtc-kmp reads the
camera formats through a freed struct and opens the camera at 4K, so on every capture session start (a camera flip
included) `pinCaptureFormat` re-picks the device format with Telegram's rule (`chooseCaptureFormat`: 8-bit 420v/420f,
reaching 30 fps, exactly 1280x720 else the smallest covering 720, binned and lowest max fps first) and sets 1/30 frame
durations; it logs `capture format chosen` and the format again 1 s later. `configureWebRtc`'s 720p output adapter
stays as the safety net. Baseline measured before the pin: source 3840x2160 at 30 fps with outbound 1280x720
(the format sizes were read as garbage, `height=0 width=681`); on the morning device run the pinned format was chosen at call start (`1280x720@30 420v max60fps binned`, was 3840x2160) and outbound never exceeded 1280x720 at 29-31 fps. webrtc-kmp's iOS flip is `stopCapture()` + `startCapture()` on a new `RTCCameraVideoCapturer`, so it starts a new capture session and is re-pinned like the camera-off/on restart (re-pinned at 09:51:26 on that run). That run's "flip, no second pin" had no `switchCamera from=` line in the iPhone log, so the flip never reached the engine; the state machine now logs `SwitchCamera in <phase>` to tell a lost tap from a lost flip.

- **Thermal and Low Power Mode.** `DevicePressure` (filled by the Apple sender) reads `NSProcessInfo` thermal state and Low Power Mode and
  caps the send rung; the ladder applies the lower of the network cap and the pressure cap and lifts it when the
  pressure clears (`CallDevicePressureTest`).
- **Camera-paused signal.** `setVideo(false)` sends a numbered `MediaStateMessage` (video, audio, seq) so the peer emits
  `RemoteVideoChanged(false)` and shows the avatar instead of a frozen frame; `MediaStateLink` drops stale numbers.
  Before it, remote video state could only turn on (`WebRtcJavaMediaStateTest`, two real engines).
- **iOS PiP rendering.** `SampleBufferVideoView` renders only while the PiP window is up; before, frames were wrapped
  and enqueued from arm time (7342 remote and 6778 self frames between arm and the first PiP start). The I420 to NV12
  copy is pooled vImage. Baseline CPU (one core): foreground 27.2 % mean, PiP showing 23.4 %. After: first drain after PiP start enqueued 40 remote frames (was 7342), then 29-30 a second; foreground CPU without PiP 26.2 % mean. Both PiP sources on the iPhone/Redmi pair are VideoToolbox pixel buffers (`converted=0`), so the vImage copy never runs there and the saving from not rendering hidden frames is about 57 us a frame (Mac microbenchmark), about 0.3 % of one core. The per-second `pip frames` line carries `cpuUs` (frame thread CPU in wrap and enqueue) to measure it on device. PiP closed about 2.8 s after the peer's hangup (criterion 2 s), dominated by signalling latency, not teardown (13 ms).
- **Android decode time.** libwebrtc's `AndroidVideoDecoder` keeps a `FrameInfo` deque that `reinitDecode` does not
  clear, so after a resolution change every output is paired with an older entry and `decodeMs` reads about 86 ms
  (a constant two frame intervals) while a real decode is about 20 ms. `ResizeResettingDecoder` clears the timings on a
  size change (`decoderNeedsReset`, `CallDecoderResetTest`); after the fix, decodeMs on the Redmi stayed 6.4-13.3 ms through an Edge-profile ladder down and back, with the longest freeze after recovery 0.9 s.

- **H.264 level.** libwebrtc offers H.264 at level 3.1 (`42e01f`, at most 3600 macroblocks a frame, 108000 a second)
  and each side encodes at the level the peer advertised. 720p30 fits it exactly, so the SDP is left as libwebrtc wrote
  it; a larger cap needs a higher level, as VideoToolbox rejects a frame over 3.1 with -12902 and the stream stops.
  The cap was 1080p until the Redmi's Qualcomm decoder was measured holding 1080p frames for 500-650 ms.
- **Resolution ladder.** libwebrtc's quality scaler only reacts to encoder QP and frame drops, so a cheap-to-encode
  picture stays at the top rung on any bitrate. `SendResolutionLadder` reads the outbound `targetBitrate` on every 5 s stats
  tick and sets `scaleResolutionDownBy`: 720p from 800 kbps, 540p from 500 kbps, 360p from 250 kbps, 270p from 150 kbps,
  else 180p; no floor. It steps straight down to the rung that fits and back up one rung at a time with 25 % headroom
  (`CallSendResolutionLadderTest`).
- **Encoder load.** libwebrtc's CPU adaptation gives a hardware encoder 200 % encode usage before it acts; the Redmi's
  sent frame rate already falls to 13-22 fps from about 150 %, with `HardwareVideoEncoder: Dropped frame, encoder queue
  full`. `SendLoadRung` caps the ladder further: two ticks under 24 fps with frames over 50 ms to encode step it down
  one rung (720, 540, 360, 270, 180; no floor), six ticks at 27 fps whose encode time, scaled to the next rung's
  pixels, stays under 40 ms step it back up. A camera slowed by low light encodes fast and never counts as slow.
- **Android decodes into textures on the root EGL context.** The low-latency factory hands `AndroidVideoDecoder` the
  shared `WebRtc.rootEglBase` context, so frames reach the renderers as OES textures with no NV12->I420 copy or YUV
  upload (software decoders stay the fallback). Texture mode has one output texture and drops a frame that finishes
  while the last is still held; before the low-latency keys that halved 1080p to 15 fps (`Too many frames backed up in
  the decoder`). With them, Redmi A/B, iPhone->Redmi 720p30, ~75 s at the top rung: byte buffers 18-22 ms decode,
  0.6 frames in flight, app CPU ~152%; textures 10-13 ms, 0.3 in flight, ~136%; both 30 fps, no drops, no freezes,
  no backed-up lines. The Redmi's first decode of iPhone video had aborted the process because the Kotlin override of
  `ResizeResettingDecoder.decode` declared `DecodeInfo` non-null while libwebrtc's JNI passes null (NullPointerException
  inside the JNI call, then `!env->ExceptionCheck()`); the parameter is nullable now. On device, steady 1280x720 30 fps:
  decodeMs 8.6-11.0, inFlight 0.3, no new freezes, zero `Too many frames backed up` lines.
- **Health logs.** Each engine logs inbound, source, outbound and candidate-pair stats every 5 s (`videoStatsLines`),
  and `watchVideoPipeline` writes camera-session interruptions and native WebRTC warnings to homebase.log. A stalled
  outbound counter with a frozen source line is a stopped camera, with a moving one a failing encoder. qp above the
  quality scaler's threshold with `limit=none` is a sender not adapting; decodeMs above 1000/fps is a decoder that cannot
  keep up; a steady inFlight (decodeMs x fps) near a picture buffer's size is a decoder holding frames. A/V sync holds
  audio back to the video's delay, which the audio line's jbMs shows.

### Keep-awake and picture-in-picture

While a call is `Connecting`, `Connected` or `Reconnecting` (`CallPhase.isInCall`) the phone screen stays on
(`KeepScreenOn`), and `AuthConnectionCoordinator.holdWebSocket("call")` keeps the notify WebSocket open even when the app is
backgrounded or in PiP, because answer, ICE and hangup ride it.

A video call that is `Connected` or `Reconnecting` goes into a system PiP window when the user leaves the app
(`CallPictureInPictureEffect`). The window takes the remote video's aspect ratio (`RemoteVideoSize`, clamped to the
2.39:1 limit both platforms enforce). Desktop and web have none.

- **Android**: auto-enter on API 31+, the user-leave-hint hook before that; mute and end-call `RemoteAction`s. The
  activity leaves PiP as soon as the call stops being eligible.
- **iOS**: Swift's `PictureInPictureManager` (behind `CallPictureInPictureBridge`) hosts the remote track in an
  `AVPictureInPictureVideoCallViewController`, fed by the receiver's native `RTCVideoTrack` (webrtc-kmp's Kotlin wrapper
  keeps it private). PiP starts automatically from inline; the window is closed when the app becomes active again and
  when the call ends. The system draws the controls. Outgoing video keeps flowing because `watchVideoPipeline` turns on
  `multitaskingCameraAccessEnabled` on webrtc-kmp's capture session as soon as it starts, where the device supports it;
  without it iOS interrupts the camera when the app leaves the foreground.

### Answering and turning video on

A video call is answered with video: every ring (in-app, desktop ring window, notification, Telecom, CallKit) has one
Accept, and only a denied camera takes it as voice. A voice call starts as voice and either side can turn its camera on
mid-call; the peer is not asked, it just starts seeing video and can turn its own camera on.

Every call negotiates one send-receive video m-line at setup. The caller adds a video transceiver with no track when it
has no camera (webrtc-java cannot add one without a track, so a placeholder goes on and comes straight off), and the
answerer sets the offered video transceiver to send-receive before answering. Turning a camera on later puts the track
on that sender with `replaceTrack` (`CallEngine.addVideo`), so nothing is renegotiated and no signal is sent. A sender
with no track sends no RTP. The peer's video state comes only from `MediaStateMessage`: the remote track exists from
setup in every call, so its arrival no longer means video. Turning the camera on also moves an earpiece call to the
speaker, as a video call starts there. `WebRtcJavaVideoUpgradeTest` runs it on two real engines with synthetic cameras.

## Platform glue

- **Android**: `DriveFcmService` hands ring/hangup pushes to `CallPushRouter` before the WorkManager hop.
  `AndroidCallCoordinator` registers a self-managed Telecom account and reports incoming calls
  (`HomebaseConnectionService`), posts a `CallStyle` full-screen-intent notification (`IncomingCallNotifier`),
  starts a microphone/camera foreground service while a call is live. `CallRingCoordinator` (homebase-chat) routes
  the pushes into `CallService` and derives every notification/Telecom/foreground-service action from
  `CallService.state` alone, so a hangup mid-lookup or a ring refused while busy cannot leave a ring behind.
  Push events are queued in arrival order inside `CallService` until the identity binds. The launch from the
  notification may show over the lock screen only until the call ends. Outgoing calls are not Telecom-registered.
  "Accept" opens `MainActivity`, asks for the microphone if needed, waits for the call to be `Incoming` and accepts;
  "Decline" sends the decline hangup. A force-stopped app receives no FCM until the user opens it again (Android).
- **iOS Simulator**: `CallKitBridge.hostsOutgoingCalls()` is false there and `CallKitMirror` then does not register
  outgoing calls. Evidence (unified log of the simulator, 5 of 5 outgoing attempts): `callservicesd` fails to open
  `facetime://?showInCallUI=1`, logs "Disconnecting call because there wont be a UI to host the call" and sends
  `CXEndCallAction`, which the app maps to a user hangup, so the caller cancelled its own call 1-3 s after the offer.
  A real device keeps the call. Call controller decisions are logged under the tags `CallController` and
  `CallStateMachine`; every `hangup()` and `decline()` logs its caller's stack.
- **iOS** (the `CallSystemUi` seam: `CallKitBridge`/`CallKitActions` in homebase-common, `CallKitManager.swift` is the iOS
  actual, `CallKitActionsAdapter` and `CallKitMirror` in homebase-chat are the Kotlin side). `CallKitManager.swift`
  registers PushKit, reports every VoIP push to CallKit before any other work, and forwards the payload to `CallPushRouter`.
  Every bridge call is hopped onto the main queue, which owns the call-UUID maps and `RTCAudioSession.useManualAudio`.
  `CallKitRingRouter` ends the CallKit call of any ring that does not leave the service ringing on that callId (replayed
  or ended id, busy, from self), and Swift ends it when no handler is set or the push is not a call. `CallKitMirror`
  mirrors outgoing/connected state, asks CallKit to answer (`requestAnswer`, a `CXAnswerCallAction`) when the user
  accepts a call CallKit is still ringing from inside the app so `didActivate` fires, and ends a locally declined or
  hung-up call through `requestEnd` (`CXEndCallAction`); remote ends use `reportCall(endedAt:)`. CallKit's answer, end and
  mute buttons go through `CallKitActionsAdapter` to the controller (tested in commonTest with a fake bridge). The VoIP
  token is sent as `voipDeviceToken` next to the FCM token (`NotificationService.onVoipToken`) and held in `VoipTokenRelay`
  until Koin is up. The relay needs the Apple `.p8` key before VoIP pushes arrive; until then rings arrive as
  time-sensitive alerts. While a call is registered with CallKit, `RTCAudioSession.useManualAudio` is on and audio is
  enabled in the provider's `didActivate` (off in `didDeactivate`); with no CallKit call it is off.
  `CXCallUpdate.hasVideo` is set from the offer via `reportVideo`. **Not verified on a device.**
  The caller name on the ring comes from `CallerNameMirror`, which keeps an App Group name map current from Kotlin;
  `CallKitManager` reads it when a PushKit wake reports the call, instead of showing the raw `senderId` until the Kotlin
  label upgrade runs (cold wakes can lag it). Cause is from code reading, not a device log.
  CallKit limits: the system incoming-call screen has no caller-image API (the photo comes only from a matching system
  Contact, and `CXHandle(type: .generic)` matches none), and its Message button needs a phone or email handle, so it
  shows Remind Me only. We keep `.generic` (odinIds are neither). `localizedCallerName` is capped at 24 characters
  (`CallKitManager.shortLabel`) so it is not cut off mid-name. Each incoming ring donates an `INStartCallIntent` with an
  `INPerson` carrying the avatar (`https://<odinId>/pub/image`) for Recents/Siri (log tag `INStartCallIntent donation`);
  the in-app ring screen shows the avatar itself.
- **Headless answer (Android)**: a call answered from a headset in a push-woken process never reaches `promoteToForeground`,
  so `AuthConnectionCoordinator` connects the WebSocket in the headless branch when a hold is set and `wsAuthResolved`
  counts a held socket as resolved while headless (`WebSocketHoldPolicyTest`); otherwise the call reached no relay.
- **Desktop**: the app is the receiver (socket offers). `DesktopCallRingSink` (driven by `CallRingCoordinator` from
  `CallService.state`, started in `startDesktopCallCoordinator`, so it works with the window minimised) posts the
  incoming-call notification through `RichNotificationDisplayer`, raises the call window with
  `DesktopAppFocusManager.requestFocus("incoming-call", "call")`, and beeps every 2 s until the call stops ringing; the incoming
  screen is the call window. No background ring when the app is closed.
- **Desktop call window**: every call phase (outgoing, incoming, in-call, ended, failed) is a separate OS window; the main
  window stays interactive and `App(hostCallOverlay = false)` does not compose `CallHost`. One `CallWindowModel`
  (Koin `single` wrapping one `CallViewModel`) feeds both windows. desktopApp cannot see homebase-chat types, so
  homebase-core exposes the chat-free `DesktopCallWindow` that `desktopApp/CallWindow.kt` hosts. The window shows while
  `CallUiState.visible` and is recreated per call (`windowKey` = callId), so it re-sizes for the new call kind and
  disposes itself after `ENDED_LINGER_MS`; Failed stays until closed. `application{}` provides no `LocalLifecycleOwner`,
  so `CallWindow` supplies its own for the call flows and the title it collects above the `Window`.
  Title is the peer name, then `call_pill_text` (`<peer> · mm:ss`) once connected (`rememberCallWindowTitle`; the macOS
  title stays visible in the transparent title bar). Min size 320x240, default 960x640 video / 420x560 voice, geometry saved per
  kind in `DesktopPreferences` (`callWindowWidthDp/HeightDp/Position`). The minimise chevron iconifies the window (the
  VM `minimized` state and pill are unused on desktop). Window close and Cmd/Ctrl+W go through `callWindowCloseAction`:
  Incoming declines, Outgoing/Connecting hang up, Connected/Reconnecting show the `call_end_confirm` dialog in the call
  window, Ended/Idle dismiss. Esc keeps `CallViewModel.endFromKeyboard` (shared with mobile). While `inProgress` the main
  window shows `OngoingCallBar` above the nav host (`CallChrome`); clicking it raises the call window via
  `DesktopAppFocusManager.requestFocus(.., WindowKeys.CALL)` (providers are keyed `main`/`call`; a keyed non-main
  focus also de-iconifies, and a raise that arrives before the window has registered is replayed on registration
  instead of falling back to the main window). The ring window is `alwaysOnTop` only while Incoming. Raising the
  window also activates the app (`Desktop.requestForeground`), which on macOS can bring the main window forward too.
  Not run by the harness: the live Mac call (scroll and type in another chat while the call window is open).
- **Desktop audio fallbacks**: if the host `AudioDeviceModule` fails to initialize, `WebRtcJavaCallEngine` falls back to the
  headless module (log `host AudioDeviceModule failed to initialize; falling back to the headless module`) and the call
  says it has no audio. A failed mic or speaker switch with no previous pick and no host default restarts the current
  device instead of leaving audio stopped (`WebRtcJavaCallEngineTest`). Neither was run on a machine without sound hardware.

## Known limits

- No TURN; no group calls. A peer whose offer has no video m-line (a build before the idle video transceiver) cannot
  receive a camera turned on mid-call; the toggle falls back to off.
- Verification code is weak against a hostile relay (see above). The shield in the call top bar opens an
  end-to-end encryption sheet showing the code (`CallEventDialogs`, shared by the desktop call window and mini window).
- Mic/camera permission is requested before Accept/Call (`CallPermissionGate`); a denied camera downgrades to voice.
- iOS link: webrtc-kmp does not bring the WebRTC framework, so `iosApp` links the SPM package `stasel/WebRTC`
  pinned to 125.0.0 (M125). Bump it together with webrtc-kmp. The extensions do not need it.
- webrtc-kmp is stale (pins M125); plan to carry patches if a blocker appears.
- Pending: end-to-end on iOS hardware (CallKit, PushKit), Windows/Linux desktop capture.
