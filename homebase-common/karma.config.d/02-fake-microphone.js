// WebAudioRecorderTest opens the microphone: Chrome's fake device answers without a prompt.
config.customLaunchers = Object.assign({}, config.customLaunchers || {}, {
    ChromeHeadlessFakeMicrophone: {
        base: "ChromeHeadless",
        flags: ["--use-fake-device-for-media-stream", "--use-fake-ui-for-media-stream"],
    },
});
config.browsers = ["ChromeHeadlessFakeMicrophone"];
