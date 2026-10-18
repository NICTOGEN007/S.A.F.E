"""Pi-side provider registries. Add a new built-in provider by writing a class
in the matching folder and listing it here."""

from core.registry import Registry

TRIGGER = Registry("trigger", {
    "keyboard": "pi_client.providers.trigger.keyboard:KeyboardTrigger",
})

RECORDER = Registry("recorder", {
    "silero_vad": "pi_client.providers.recorder.silero_vad:SileroVADRecorder",
    "fixed_duration": "pi_client.providers.recorder.fixed_duration:FixedDurationRecorder",
})

PLAYER = Registry("player", {
    "sounddevice": "pi_client.providers.player.sounddevice_player:SoundDevicePlayer",
    "none": "pi_client.providers.player.none:NoPlayer",
})

FALLBACK_VOICE = Registry("fallback voice", {
    "pyttsx3": "pi_client.providers.fallback_voice.pyttsx3_voice:Pyttsx3Voice",
    "print": "pi_client.providers.fallback_voice.print_voice:PrintVoice",
})
