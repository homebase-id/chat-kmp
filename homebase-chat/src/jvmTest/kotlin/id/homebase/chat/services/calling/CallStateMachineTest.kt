package id.homebase.chat.services.calling

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class CallStateMachineTest {
    private val frodo = "frodo.baggins.demo.rocks"
    private val sam = "samwise.gamgee.demo.rocks"
    private val machine = CallStateMachine(frodo)
    private val c = "c1"

    private fun CallStateMachine.step(s: CallState, e: CallEvent, now: Long = 1_000) = reduce(s, e, now)

    private fun signal(from: String, sig: CallSignal, at: Long = 0) = CallEvent.Signal(InboundSignal(from, sig, at))
    private fun fromSam(sig: CallSignal) = signal(sam, sig)

    private val idle = CallState()
    private val outgoing = machine.step(idle, CallEvent.UserCall(c, sam, false)).state
    private val incoming = machine.step(idle, fromSam(CallSignal.Offer(c, "sdp", false)), now = 0).state
    private val connecting = machine.step(outgoing, fromSam(CallSignal.Answer(c, "ans"))).state
    private val connected = machine.step(connecting, CallEvent.Media(MediaEvent.Connected), now = 5_000).state
    private val reconnecting = machine.step(connected, CallEvent.Media(MediaEvent.Disconnected)).state
    private val ended = machine.step(outgoing, CallEvent.UserHangup).state
    private val active = mapOf(
        "outgoing" to outgoing, "incoming" to incoming, "connecting" to connecting,
        "connected" to connected, "reconnecting" to reconnecting,
    )

    private fun assertNoOp(s: CallState, e: CallEvent, now: Long = 1_000) =
        assertEquals(CallTransition(s), machine.step(s, e, now), "no-op expected for $e in ${s.phase}")

    private fun hangupEffects(reason: HangupReason?, self: HangupReason? = null) = buildList {
        add(CallEffect.CancelTimers)
        add(CallEffect.ReleaseEngine)
        if (reason != null) add(CallEffect.SendSignal(sam, CallSignal.Hangup(c, reason)))
        if (self != null) add(CallEffect.SendSignal(frodo, CallSignal.Hangup(c, self)))
    }

    private fun assertEnds(t: CallTransition, reason: CallEndReason, notify: HangupReason?, self: HangupReason? = null) {
        assertEquals(CallPhase.Ended(reason), t.state.phase)
        assertEquals(hangupEffects(notify, self), t.effects)
    }

    private val candidate = LocalCandidate("cand", "0", 0)
    private val addCandidate = CallEffect.AddIce("cand", "0", 0)

    @Test
    fun iceCarryingTheAnswerAppliesItBeforeItsCandidates() {
        val t = machine.step(outgoing, fromSam(CallSignal.Ice.of(c, listOf(candidate), CallSignal.Answer(c, "ans", offerSeq = 1))))
        assertEquals(CallPhase.Connecting, t.state.phase)
        val apply = t.effects.indexOf(CallEffect.ApplyRemoteAnswer("ans", 1))
        assertTrue(apply >= 0 && apply < t.effects.indexOf(addCandidate), "answer before candidates: ${t.effects}")
        assertEquals(listOf(addCandidate), machine.step(connecting, fromSam(CallSignal.Ice.of(c, listOf(candidate), CallSignal.Answer(c, "ans")))).effects)
    }

    @Test
    fun iceCarryingARestartAnswersItAsCarriedBeforeItsCandidates() {
        val callee = CallState(phase = CallPhase.Connected, callId = c, peer = sam, direction = CallDirection.Incoming)
        val t = machine.step(callee, fromSam(CallSignal.Ice.of(c, listOf(candidate), CallSignal.Restart(c, "r"))))
        assertEquals(listOf(CallEffect.AnswerRestart("r", carried = true), addCandidate), t.effects)
    }

    @Test
    fun iceCarryingARestartAnswerAppliesItOnlyWhileTheRestartIsPending() {
        val carried = fromSam(CallSignal.Ice.of(c, listOf(candidate), CallSignal.RestartAnswer(c, "ra")))
        val t = machine.step(reconnecting, carried)
        assertEquals(false, t.state.restartPending)
        assertEquals(CallEffect.ApplyRemoteAnswer("ra"), t.effects.first())
        assertEquals(listOf(addCandidate), machine.step(t.state, carried).effects)
    }

    @Test
    fun setupStatesAreInTheExpectedPhases() {
        assertEquals(CallPhase.Outgoing, outgoing.phase)
        assertEquals(CallPhase.Incoming, incoming.phase)
        assertEquals(CallPhase.Connecting, connecting.phase)
        assertEquals(CallPhase.Connected, connected.phase)
        assertEquals(CallPhase.Reconnecting, reconnecting.phase)
        assertEquals(CallPhase.Ended(CallEndReason.Cancelled), ended.phase)
    }

    @Test
    fun userCallFromIdleAndEndedStartsOutgoing() {
        listOf(idle, ended).forEach {
            val t = machine.step(it, CallEvent.UserCall(c, sam, true))
            assertEquals(CallPhase.Outgoing, t.state.phase)
            assertEquals(CallDirection.Outgoing, t.state.direction)
            assertEquals(sam, t.state.peer)
            assertEquals(c, t.state.callId)
            assertEquals(true, t.state.media.localVideo)
            assertEquals(listOf(CallEffect.CreateOffer(true), CallEffect.StartTimer(CallTimer.Ring, c)), t.effects)
        }
    }

    @Test
    fun userCallWhileActiveOrToSelfIsIgnored() {
        active.values.forEach { assertNoOp(it, CallEvent.UserCall("c2", "gimli.demo.rocks", false)) }
        assertNoOp(idle, CallEvent.UserCall("c2", frodo, false))
    }

    @Test
    fun offerInIdleRingsAndAcknowledges() {
        val t = machine.step(idle, fromSam(CallSignal.Offer(c, "sdp", true)), now = 0)
        assertEquals(CallPhase.Incoming, t.state.phase)
        assertEquals(CallDirection.Incoming, t.state.direction)
        assertEquals(sam, t.state.peer)
        assertEquals("sdp", t.state.pendingOfferSdp)
        assertEquals(true, t.state.media.remoteVideo)
        assertEquals(
            listOf(CallEffect.SendSignal(sam, CallSignal.Ringing(c)), CallEffect.StartTimer(CallTimer.Ring, c)),
            t.effects,
        )
    }

    @Test
    fun staleOwnAndDuplicateOffersAreIgnored() {
        assertNoOp(idle, signal(sam, CallSignal.Offer(c, "sdp", false), at = 1), now = RING_TIMEOUT_MS + 2)
        assertNoOp(idle, signal(frodo, CallSignal.Offer(c, "sdp", false)))
        assertNoOp(incoming, fromSam(CallSignal.Offer(c, "sdp", false)))
    }

    @Test
    fun offerWhileBusyIsRefusedWithBusyAndStateKept() {
        val gimli = "gimli.demo.rocks"
        listOf(connecting, connected, reconnecting, incoming).forEach {
            val t = machine.step(it, signal(gimli, CallSignal.Offer("c9", "x", false)))
            assertEquals(it, t.state)
            assertEquals(listOf(CallEffect.SendSignal(gimli, CallSignal.Hangup("c9", HangupReason.Busy))), t.effects)
        }
        val t = machine.step(outgoing, signal(gimli, CallSignal.Offer("c9", "x", false)))
        assertEquals(outgoing, t.state)
        assertEquals(listOf(CallEffect.SendSignal(gimli, CallSignal.Hangup("c9", HangupReason.Busy))), t.effects)
    }

    @Test
    fun glareLowerOdinIdKeepsItsOffer() {
        assertNoOp(outgoing, fromSam(CallSignal.Offer("c-sam", "sdp", false)))
    }

    @Test
    fun glareHigherOdinIdRetractsAndAnswers() {
        val samMachine = CallStateMachine(sam)
        val out = samMachine.step(idle, CallEvent.UserCall("c-sam", frodo, false)).state
        val t = samMachine.step(out, signal(frodo, CallSignal.Offer(c, "sdp", true)))
        assertEquals(CallPhase.Connecting, t.state.phase)
        assertEquals(c, t.state.callId)
        assertEquals(CallDirection.Incoming, t.state.direction)
        assertEquals(true, t.state.media.remoteVideo)
        assertEquals(
            listOf(
                CallEffect.CancelTimers,
                CallEffect.ReleaseEngine,
                CallEffect.SendSignal(frodo, CallSignal.Hangup("c-sam", HangupReason.AnsweredElsewhere)),
                CallEffect.CreateAnswer("sdp", false),
                CallEffect.StartTimer(CallTimer.Connect, c),
            ),
            t.effects,
        )
    }

    @Test
    fun userAcceptInIncomingAnswers() {
        val t = machine.step(incoming, CallEvent.UserAccept)
        assertEquals(CallPhase.Connecting, t.state.phase)
        assertEquals(null, t.state.pendingOfferSdp)
        assertEquals(
            listOf(
                CallEffect.CancelTimers,
                CallEffect.CreateAnswer("sdp", false),
                CallEffect.StartTimer(CallTimer.Connect, c),
            ),
            t.effects,
        )
    }

    @Test
    fun callerTellsTheCalleeDevicesWhichOneAnswered() {
        val t = machine.step(outgoing, CallEvent.Signal(InboundSignal(sam, CallSignal.Answer(c, "answer"), 1_000)))
        assertTrue(CallEffect.SendSignal(sam, CallSignal.Hangup(c, HangupReason.AnsweredElsewhere)) in t.effects)
    }

    @Test
    fun callerTellsTheCalleeDevicesWhichOneDeclined() {
        val t = machine.step(outgoing, CallEvent.Signal(InboundSignal(sam, CallSignal.Hangup(c, HangupReason.Declined), 1_000)))
        assertEquals(CallPhase.Ended(CallEndReason.Declined), t.state.phase)
        assertTrue(CallEffect.SendSignal(sam, CallSignal.Hangup(c, HangupReason.DeclinedElsewhere)) in t.effects)
        val busy = machine.step(outgoing, CallEvent.Signal(InboundSignal(sam, CallSignal.Hangup(c, HangupReason.Busy), 1_000)))
        assertTrue(CallEffect.SendSignal(sam, CallSignal.Hangup(c, HangupReason.Cancelled)) in busy.effects)
    }

    @Test
    fun userAcceptOutsideIncomingIsIgnored() {
        listOf(idle, ended, outgoing, connecting, connected, reconnecting).forEach { assertNoOp(it, CallEvent.UserAccept) }
    }

    @Test
    fun localHangupInEveryPhase() {
        assertEnds(machine.step(outgoing, CallEvent.UserHangup), CallEndReason.Cancelled, HangupReason.Cancelled)
        assertEnds(machine.step(incoming, CallEvent.UserDecline), CallEndReason.Declined, HangupReason.Declined)
        assertEnds(machine.step(incoming, CallEvent.UserHangup), CallEndReason.Declined, HangupReason.Declined)
        listOf(connecting, connected, reconnecting).forEach {
            assertEnds(machine.step(it, CallEvent.UserHangup), CallEndReason.Hangup(remote = false), HangupReason.Normal)
        }
        listOf(idle, ended).forEach {
            assertNoOp(it, CallEvent.UserHangup)
            assertNoOp(it, CallEvent.UserDecline)
        }
    }

    @Test
    fun remoteHangupInEveryPhase() {
        fun hang(reason: HangupReason = HangupReason.Normal) = fromSam(CallSignal.Hangup(c, reason))
        assertEnds(machine.step(outgoing, hang(HangupReason.Declined)), CallEndReason.Declined, HangupReason.DeclinedElsewhere)
        assertEnds(machine.step(outgoing, hang(HangupReason.Busy)), CallEndReason.Busy, HangupReason.Cancelled)
        assertEnds(machine.step(outgoing, hang()), CallEndReason.Failed(FailReason.Other), HangupReason.Cancelled)
        assertEnds(machine.step(incoming, hang(HangupReason.Cancelled)), CallEndReason.Cancelled, null)
        assertEnds(machine.step(incoming, hang(HangupReason.Missed)), CallEndReason.Missed, null)
        listOf(connecting, connected, reconnecting).forEach {
            assertEnds(machine.step(it, hang()), CallEndReason.Hangup(remote = true), null)
        }
    }

    @Test
    fun answerFromOwnIdentityIsIgnored() {
        listOf(incoming, outgoing, connecting, connected, reconnecting).forEach {
            assertNoOp(it, signal(frodo, CallSignal.Answer(c, "x")))
        }
    }

    @Test
    fun answerFromPeerMovesOutgoingToConnecting() {
        val t = machine.step(outgoing, fromSam(CallSignal.Answer(c, "ans")))
        assertEquals(CallPhase.Connecting, t.state.phase)
        assertEquals(
            listOf(
                CallEffect.CancelTimers,
                CallEffect.SendSignal(sam, CallSignal.Hangup(c, HangupReason.AnsweredElsewhere)),
                CallEffect.ApplyRemoteAnswer("ans"), CallEffect.StartTimer(CallTimer.Connect, c)),
            t.effects,
        )
        listOf(incoming, connecting, connected, reconnecting).forEach { assertNoOp(it, fromSam(CallSignal.Answer(c, "ans"))) }
    }

    @Test
    fun ringMarksPeerRingingOnlyWhileOutgoing() {
        assertEquals(true, machine.step(outgoing, fromSam(CallSignal.Ringing(c))).state.peerRinging)
        listOf(incoming, connecting, connected, reconnecting).forEach { assertNoOp(it, fromSam(CallSignal.Ringing(c))) }
    }

    @Test
    fun remoteIceBecomesAddIceEffect() {
        active.values.forEach {
            val t = machine.step(it, fromSam(CallSignal.Ice(c, "cand", "0", 1)))
            assertEquals(it, t.state)
            assertEquals(listOf(CallEffect.AddIce("cand", "0", 1)), t.effects)
        }
    }

    @Test
    fun signalsForAForeignCallOrSenderOrWhileInactiveAreIgnored() {
        val hang = CallSignal.Hangup(c)
        active.values.forEach {
            assertNoOp(it, fromSam(CallSignal.Hangup("other", HangupReason.Normal)))
            assertNoOp(it, signal("gimli.demo.rocks", hang))
            assertNoOp(it, signal(frodo, hang))
            assertNoOp(it, signal("gimli.demo.rocks", CallSignal.Ice(c, "x")))
        }
        listOf(idle, ended).forEach {
            assertNoOp(it, fromSam(hang))
            assertNoOp(it, fromSam(CallSignal.Ice(c, "x")))
            assertNoOp(it, fromSam(CallSignal.Answer(c, "x")))
        }
    }

    @Test
    fun ringTimerEndsMissedWithTheCorrectNotification() {
        assertEnds(machine.step(outgoing, CallEvent.TimerFired(CallTimer.Ring, c)), CallEndReason.Missed, HangupReason.Missed)
        assertEnds(machine.step(incoming, CallEvent.TimerFired(CallTimer.Ring, c)), CallEndReason.Missed, null)
        listOf(connecting, connected, reconnecting, idle, ended).forEach {
            assertNoOp(it, CallEvent.TimerFired(CallTimer.Ring, c))
        }
    }

    @Test
    fun connectTimerFailsOnlyWhileConnecting() {
        assertEnds(
            machine.step(connecting, CallEvent.TimerFired(CallTimer.Connect, c)),
            CallEndReason.Failed(FailReason.NoRoute),
            HangupReason.Normal,
        )
        listOf(outgoing, incoming, connected, reconnecting, idle).forEach {
            assertNoOp(it, CallEvent.TimerFired(CallTimer.Connect, c))
        }
    }

    @Test
    fun reconnectTicksCountUpThenFail() {
        var s = reconnecting
        assertEquals(1, s.reconnectAttempt)
        repeat(MAX_RECONNECT_ATTEMPTS - 1) {
            val t = machine.step(s, CallEvent.TimerFired(CallTimer.Reconnect, c))
            assertEquals(listOf(CallEffect.RestartIce), t.effects)
            s = t.state
        }
        assertEquals(MAX_RECONNECT_ATTEMPTS, s.reconnectAttempt)
        assertEnds(
            machine.step(s, CallEvent.TimerFired(CallTimer.Reconnect, c)),
            CallEndReason.Failed(FailReason.NoRoute),
            HangupReason.Normal,
        )
        listOf(connected, connecting).forEach { assertNoOp(it, CallEvent.TimerFired(CallTimer.Reconnect, c)) }
    }

    @Test
    fun staleTimerForAnotherCallIsIgnored() {
        active.values.forEach { s -> CallTimer.entries.forEach { assertNoOp(s, CallEvent.TimerFired(it, "old")) } }
    }

    @Test
    fun mediaConnectedTransitions() {
        val t = machine.step(connecting, CallEvent.Media(MediaEvent.Connected), now = 7_000)
        assertEquals(CallPhase.Connected, t.state.phase)
        assertEquals(7_000L, t.state.connectedAtMs)
        assertEquals(listOf(CallEffect.CancelTimers), t.effects)

        val answered = machine.step(reconnecting, fromSam(CallSignal.RestartAnswer(c, "ra"))).state
        val r = machine.step(answered, CallEvent.Media(MediaEvent.Connected))
        assertEquals(CallPhase.Connected, r.state.phase)
        assertEquals(0, r.state.reconnectAttempt)
        assertEquals(5_000L, r.state.connectedAtMs)
        assertEquals(listOf(CallEffect.CancelTimers), r.effects)

        listOf(idle, ended, outgoing, incoming, connected).forEach { assertNoOp(it, CallEvent.Media(MediaEvent.Connected)) }
    }

    @Test
    fun callerLinkUpBeforeTheRestartAnswerStaysReconnectingUntilItArrives() {
        val linkUp = machine.step(reconnecting, CallEvent.Media(MediaEvent.Connected))
        assertEquals(CallPhase.Reconnecting, linkUp.state.phase)
        assertEquals(emptyList(), linkUp.effects)

        val answered = machine.step(linkUp.state, fromSam(CallSignal.RestartAnswer(c, "ra")))
        assertEquals(CallPhase.Connected, answered.state.phase)
        assertEquals(listOf(CallEffect.ApplyRemoteAnswer("ra"), CallEffect.CancelTimers), answered.effects)

        assertNoOp(answered.state, fromSam(CallSignal.RestartAnswer(c, "ra")))
    }

    @Test
    fun mediaDisconnectedOnlyFromConnected() {
        val t = machine.step(connected, CallEvent.Media(MediaEvent.Disconnected))
        assertEquals(CallPhase.Reconnecting, t.state.phase)
        assertEquals(1, t.state.reconnectAttempt)
        assertEquals(listOf(CallEffect.StartTimer(CallTimer.Reconnect, c), CallEffect.RestartIce), t.effects)
        listOf(idle, outgoing, incoming, connecting, reconnecting).forEach {
            assertNoOp(it, CallEvent.Media(MediaEvent.Disconnected))
        }
    }

    @Test
    fun mediaFailureAndEngineErrorEndActiveCalls() {
        active.forEach { (_, s) ->
            assertEnds(
                machine.step(s, CallEvent.Media(MediaEvent.Failed(FailReason.Other))),
                CallEndReason.Failed(FailReason.Other),
                HangupReason.Normal,
            )
            assertEnds(
                machine.step(s, CallEvent.EngineError(FailReason.Permission)),
                CallEndReason.Failed(FailReason.Permission),
                HangupReason.Normal,
            )
        }
        listOf(idle, ended).forEach {
            assertNoOp(it, CallEvent.Media(MediaEvent.Failed(FailReason.Other)))
            assertNoOp(it, CallEvent.EngineError(FailReason.Other))
        }
    }

    @Test
    fun remoteVideoAndQualityUpdateState() {
        val v = machine.step(connected, CallEvent.Media(MediaEvent.RemoteVideoChanged(true)))
        assertEquals(true, v.state.media.remoteVideo)
        assertEquals(emptyList(), v.effects)
        val q = machine.step(connected, CallEvent.Media(MediaEvent.QualityChanged(CallQuality.Poor)))
        assertEquals(CallQuality.Poor, q.state.quality)
    }

    @Test
    fun remoteCameraAndMicTurningOffAndBackOnFollowThePeer() {
        val on = machine.step(connected, CallEvent.Media(MediaEvent.RemoteVideoChanged(true))).state
        val off = machine.step(on, CallEvent.Media(MediaEvent.RemoteVideoChanged(false)))
        assertEquals(false, off.state.media.remoteVideo)
        assertEquals(emptyList(), off.effects)
        assertEquals(true, machine.step(off.state, CallEvent.Media(MediaEvent.RemoteVideoChanged(true))).state.media.remoteVideo)

        val muted = machine.step(connected, CallEvent.Media(MediaEvent.RemoteMuteChanged(true)))
        assertEquals(true, muted.state.media.remoteMuted)
        assertEquals(emptyList(), muted.effects)
        assertEquals(false, machine.step(muted.state, CallEvent.Media(MediaEvent.RemoteMuteChanged(false))).state.media.remoteMuted)
    }

    @Test
    fun localIceIsHeldWhileOutgoingTrickledAfterTheAnswerAndDroppedWhileIncoming() {
        val ice = CallEvent.Media(MediaEvent.LocalIce("cand", "0", 1))
        machine.step(outgoing, ice).let {
            assertEquals(outgoing, it.state)
            assertEquals(listOf(CallEffect.HoldIce("cand", "0", 1)), it.effects)
        }
        listOf(connecting, connected, reconnecting).forEach {
            val t = machine.step(it, ice)
            assertEquals(it, t.state)
            assertEquals(listOf(CallEffect.TrickleIce("cand", "0", 1)), t.effects)
        }
        assertNoOp(incoming, ice)
    }

    @Test
    fun turningTheCameraOnInAVoiceCallAddsVideoOnceWithoutRenegotiatingAndAVideoCallJustToggles() {
        listOf(connecting, connected, reconnecting).forEach { live ->
            assertEquals(false, live.localVideoTrack)
            val t = machine.step(live, CallEvent.SetVideo(true))
            assertEquals(listOf(CallEffect.AddVideo, CallEffect.SetRoute(AudioRoute.Speaker)), t.effects, "${live.phase}")
            assertEquals(AudioRoute.Speaker, t.state.media.route)
            assertEquals(live.restartPending, t.state.restartPending, "no offer goes out for the camera")
        }
        val onHeadset = connected.copy(media = connected.media.copy(route = AudioRoute.Bluetooth))
        machine.step(onHeadset, CallEvent.SetVideo(true)).let {
            assertEquals(listOf(CallEffect.AddVideo), it.effects)
            assertEquals(AudioRoute.Bluetooth, it.state.media.route)
        }

        val upgraded = machine.step(connected, CallEvent.SetVideo(true))
        assertEquals(true, upgraded.state.localVideoTrack)
        assertEquals(listOf(CallEffect.SetVideo(false)), machine.step(upgraded.state, CallEvent.SetVideo(false)).effects)
        assertEquals(listOf(CallEffect.SetVideo(true)), machine.step(upgraded.state, CallEvent.SetVideo(true)).effects)

        val noCamera = machine.step(upgraded.state, CallEvent.NoLocalVideoTrack).state
        assertEquals(false, noCamera.localVideoTrack)

        val videoCall = machine.step(idle, CallEvent.UserCall(c, sam, true)).state
        assertEquals(true, videoCall.localVideoTrack)
        val videoConnected = machine.step(machine.step(videoCall, fromSam(CallSignal.Answer(c, "ans"))).state, CallEvent.Media(MediaEvent.Connected)).state
        assertEquals(listOf(CallEffect.SetVideo(true)), machine.step(videoConnected, CallEvent.SetVideo(true)).effects)
    }

    @Test
    fun controlsApplyWhileTheCallIsLiveAndAreIgnoredOtherwise() {
        listOf(outgoing, connecting, connected, reconnecting).forEach {
            machine.step(it, CallEvent.SetMuted(true)).let { t ->
                assertEquals(true, t.state.media.muted)
                assertEquals(listOf(CallEffect.SetMuted(true)), t.effects)
            }
            machine.step(it, CallEvent.SetVideo(true)).let { t ->
                assertEquals(true, t.state.media.localVideo)
                assertEquals(
                    if (it === outgoing) listOf(CallEffect.SetVideo(true)) else listOf(CallEffect.AddVideo, CallEffect.SetRoute(AudioRoute.Speaker)),
                    t.effects,
                )
            }
            machine.step(it, CallEvent.SwitchCamera).let { t ->
                assertEquals(CameraFacing.Back, t.state.media.camera)
                assertEquals(listOf(CallEffect.SwitchCamera), t.effects)
            }
            machine.step(it, CallEvent.SetRoute(AudioRoute.Speaker)).let { t ->
                assertEquals(AudioRoute.Speaker, t.state.media.route)
                assertEquals(listOf(CallEffect.SetRoute(AudioRoute.Speaker)), t.effects)
            }
        }
        listOf(idle, incoming, ended).forEach {
            assertNoOp(it, CallEvent.SetMuted(true))
            assertNoOp(it, CallEvent.SetVideo(true))
            assertNoOp(it, CallEvent.SwitchCamera)
            assertNoOp(it, CallEvent.SetRoute(AudioRoute.Speaker))
        }
    }

    @Test
    fun aRouteThePlatformReportsReplacesTheRequestedOneSoOneTapMovesTheAudio() {
        val onSpeaker = machine.step(connected, CallEvent.SetRoute(AudioRoute.Speaker)).state
        val reported = machine.step(onSpeaker, CallEvent.Media(MediaEvent.RouteChanged(AudioRoute.Earpiece)))
        assertEquals(AudioRoute.Earpiece, reported.state.media.route)
        assertEquals(emptyList(), reported.effects)

        val tapped = machine.step(reported.state, CallEvent.SetRoute(AudioRoute.Speaker))
        assertEquals(listOf(CallEffect.SetRoute(AudioRoute.Speaker)), tapped.effects)
        assertEquals(AudioRoute.Speaker, tapped.state.media.route)
    }

    @Test
    fun switchCameraTogglesBackToFront() {
        val back = machine.step(connected, CallEvent.SwitchCamera).state
        assertEquals(CameraFacing.Front, machine.step(back, CallEvent.SwitchCamera).state.media.camera)
        assertNotNull(back.callId)
    }

    @Test
    fun glareYieldRetractsTheRingOnThePeersOtherDevices() {
        val samMachine = CallStateMachine(sam)
        val out = samMachine.step(idle, CallEvent.UserCall("c-sam", frodo, false)).state
        val yielded = samMachine.step(out, signal(frodo, CallSignal.Offer(c, "sdp", true)))
        val hangup = yielded.effects.filterIsInstance<CallEffect.SendSignal>().map { it.signal }.filterIsInstance<CallSignal.Hangup>().single()
        assertEquals(CallPushKind.Handled, CallChannel.outbound(frodo, hangup).push?.kind)
        assertNull(CallChannel.outbound(frodo, CallSignal.Hangup("c-sam", HangupReason.Busy)).push)
    }

    @Test
    fun glareYieldCarriesMuteCameraAndRouteOntoTheAnsweringEngine() {
        val samMachine = CallStateMachine(sam)
        var out = samMachine.step(idle, CallEvent.UserCall("c-sam", frodo, true)).state
        out = samMachine.step(out, CallEvent.SetMuted(true)).state
        out = samMachine.step(out, CallEvent.SwitchCamera).state
        out = samMachine.step(out, CallEvent.SetRoute(AudioRoute.Speaker)).state
        val effects = samMachine.step(out, signal(frodo, CallSignal.Offer(c, "sdp", true))).effects
        val answerAt = effects.indexOf(CallEffect.CreateAnswer("sdp", true))
        assertTrue(answerAt >= 0)
        assertEquals(
            listOf(CallEffect.SetMuted(true), CallEffect.SwitchCamera, CallEffect.SetRoute(AudioRoute.Speaker)),
            effects.subList(answerAt + 1, answerAt + 4),
        )
    }

    @Test
    fun endingReleasesCameraAndMicBeforeTheHangupIsSent() {
        val effects = machine.step(connected, CallEvent.UserHangup).effects
        assertTrue(effects.indexOf(CallEffect.ReleaseEngine) < effects.indexOfFirst { it is CallEffect.SendSignal })
    }

    @Test
    fun anAcceptBeforeTheOfferAnswersWithTheCameraOff() {
        val pushed = machine.step(idle, CallEvent.PushRing(c, sam)).state
        val accepted = machine.step(pushed, CallEvent.UserAccept).state
        val t = machine.step(accepted, fromSam(CallSignal.Offer(c, "video-offer", true)), now = 0)
        assertEquals(false, t.state.media.localVideo)
        assertTrue(CallEffect.CreateAnswer("video-offer", false) in t.effects)
    }

    @Test
    fun aRingPushOlderThanTheRingTimeoutIsDropped() {
        val sentAt = 1_000L
        assertNoOp(idle, CallEvent.PushRing(c, sam, sentAt), now = sentAt + RING_TIMEOUT_MS + 1)
        assertEquals(CallPhase.Incoming, machine.step(idle, CallEvent.PushRing(c, sam, sentAt), now = sentAt + 5_000).state.phase)
        assertEquals(CallPhase.Incoming, machine.step(idle, CallEvent.PushRing(c, sam), now = 10 * RING_TIMEOUT_MS).state.phase)
    }

    @Test
    fun theEndTimeIsStampedOnceWhenTheCallEnds() {
        val endedAt = machine.step(connected, CallEvent.UserHangup, now = 9_000).state
        assertEquals(9_000, endedAt.endedAtMs)
        assertEquals(9_000, machine.step(endedAt, CallEvent.UserHangup, now = 12_000).state.endedAtMs)
    }

    @Test
    fun glareIsDecidedByOdinIdOrderWhicheverOfferArrivesFirst() {
        val samMachine = CallStateMachine(sam)
        val samOut = samMachine.step(idle, CallEvent.UserCall("c-sam", frodo, false)).state
        val frodoOut = machine.step(idle, CallEvent.UserCall("c-frodo", sam, false)).state
        val atSam = samMachine.step(samOut, signal(frodo, CallSignal.Offer("c-frodo", "o1", false)))
        val atFrodo = machine.step(frodoOut, fromSam(CallSignal.Offer("c-sam", "o2", false)))
        assertEquals(CallPhase.Connecting, atSam.state.phase)
        assertEquals("c-frodo", atSam.state.callId)
        assertEquals(CallTransition(frodoOut), atFrodo)
        assertEquals(CallTransition(frodoOut), machine.step(frodoOut, fromSam(CallSignal.Offer("c-sam", "o3", false).copy(seq = 1))))
    }

    @Test
    fun aRepublishedOfferReplacesTheHeldOneOnlyWhenNewerAndNeverRerings() {
        val first = machine.step(idle, fromSam(CallSignal.Offer(c, "bare", false)), now = 0).state
        val newer = machine.step(first, fromSam(CallSignal.Offer(c, "with-candidates", false, seq = 2)), now = 0)
        assertEquals("with-candidates", newer.state.pendingOfferSdp)
        assertEquals(2, newer.state.offerSeq)
        assertEquals(emptyList(), newer.effects)
        assertEquals(CallTransition(newer.state), machine.step(newer.state, fromSam(CallSignal.Offer(c, "older", false, seq = 1)), now = 0))
        assertEquals(CallTransition(newer.state), machine.step(newer.state, fromSam(CallSignal.Offer(c, "dup", false, seq = 2)), now = 0))
    }

    @Test
    fun aLateRepublishedOfferAfterAcceptIsIgnored() {
        val accepted = machine.step(incoming, CallEvent.UserAccept).state
        assertEquals(CallTransition(accepted), machine.step(accepted, fromSam(CallSignal.Offer(c, "late", false, seq = 3)), now = 0))
    }

    @Test
    fun aPushWokenCalleeTakesTheRetainedOfferWithItsSeq() {
        val pushed = machine.step(idle, CallEvent.PushRing(c, sam)).state
        val offered = machine.step(pushed, fromSam(CallSignal.Offer(c, "rich", false, seq = 4)), now = 0)
        assertEquals("rich", offered.state.pendingOfferSdp)
        assertEquals(4, offered.state.offerSeq)
    }

    @Test
    fun theCallerKeepsTheFirstAnsweringDeviceAndTellsALateOneAgain() {
        val t = machine.step(outgoing, fromSam(CallSignal.Answer(c, "ans", device = "s1")))
        assertEquals("s1", t.state.peerDevice)
        assertTrue(CallEffect.SendSignal(sam, CallSignal.Hangup(c, HangupReason.AnsweredElsewhere, chosen = "s1")) in t.effects)

        val late = machine.step(t.state, fromSam(CallSignal.Answer(c, "ans2", device = "s2")))
        assertEquals(t.state, late.state)
        assertEquals(listOf(CallEffect.SendSignal(sam, CallSignal.Hangup(c, HangupReason.AnsweredElsewhere, chosen = "s1"))), late.effects)
    }

    @Test
    fun theCallerDropsEverythingElseFromAnUnchosenDevice() {
        val connected = machine.step(
            machine.step(outgoing, fromSam(CallSignal.Answer(c, "ans", device = "s1"))).state,
            CallEvent.Media(MediaEvent.Connected),
        ).state
        listOf(
            CallSignal.Hangup(c, HangupReason.Normal, device = "s2"),
            CallSignal.Ice(c, "cand", device = "s2"),
            CallSignal.RestartAnswer(c, "sdp", device = "s2"),
        ).forEach { assertNoOp(connected, fromSam(it)) }
        assertEquals(CallPhase.Ended(CallEndReason.Hangup(remote = true)), machine.step(connected, fromSam(CallSignal.Hangup(c, device = "s1"))).state.phase)
        assertEquals(CallPhase.Ended(CallEndReason.Hangup(remote = true)), machine.step(connected, fromSam(CallSignal.Hangup(c))).state.phase)
    }

    @Test
    fun aCalleeDeviceThatAnsweredTooEndsWhenTheCallerChoseAnother() {
        val device = CallStateMachine(frodo, "f1")
        val answered = device.step(device.step(idle, fromSam(CallSignal.Offer(c, "sdp", false)), now = 0).state, CallEvent.UserAccept).state
        assertEquals(CallPhase.Connecting, answered.phase)

        val lost = device.step(answered, fromSam(CallSignal.Hangup(c, HangupReason.AnsweredElsewhere, chosen = "f2")))
        assertEquals(CallPhase.Ended(CallEndReason.AnsweredElsewhere), lost.state.phase)
        assertEquals(listOf(CallEffect.CancelTimers, CallEffect.ReleaseEngine), lost.effects)

        assertEquals(CallTransition(answered), device.step(answered, fromSam(CallSignal.Hangup(c, HangupReason.AnsweredElsewhere, chosen = "f1"))))
        assertEquals(CallTransition(answered), device.step(answered, fromSam(CallSignal.Hangup(c, HangupReason.AnsweredElsewhere))))
    }

    @Test
    fun theCalleeAsksForARestartAndTheCallerRestartsOnlyOnceInCall() {
        val callee = CallStateMachine(frodo)
        val answered = callee.step(callee.step(idle, fromSam(CallSignal.Offer(c, "sdp", false)), now = 0).state, CallEvent.UserAccept).state
        val up = callee.step(answered, CallEvent.Media(MediaEvent.Connected)).state
        val drop = callee.step(up, CallEvent.Media(MediaEvent.Disconnected))
        assertEquals(CallPhase.Reconnecting, drop.state.phase)
        assertEquals(
            listOf(CallEffect.StartTimer(CallTimer.Reconnect, c), CallEffect.SendSignal(sam, CallSignal.RestartRequest(c))),
            drop.effects,
        )

        val asked = machine.step(connected, fromSam(CallSignal.RestartRequest(c)))
        assertEquals(listOf(CallEffect.RestartIce), asked.effects)
        assertTrue(asked.state.restartPending)
        assertEquals(CallPhase.Connected, asked.state.phase)
        listOf(outgoing, connecting, ended).forEach { assertNoOp(it, fromSam(CallSignal.RestartRequest(c))) }
        assertNoOp(drop.state, fromSam(CallSignal.RestartRequest(c)))
    }
}

