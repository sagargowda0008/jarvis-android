package app.shilex.android.local

/** A short human name for a command, for the Activity list and usage counts. */
val LocalCommand.label: String
    get() = when (val command = this) {
        is LocalCommand.SetVolume, is LocalCommand.StepVolume -> "Volume"
        is LocalCommand.Mute -> if (command.on) "Mute" else "Unmute"
        is LocalCommand.Media -> "Music: ${command.key.name.lowercase()}"
        is LocalCommand.Torch -> "Flashlight"
        LocalCommand.Battery -> "Battery"
        LocalCommand.Time -> "Time"
        LocalCommand.Date -> "Date"
        is LocalCommand.Timer -> "Timer"
        is LocalCommand.Alarm -> "Alarm"
        is LocalCommand.OpenApp -> "Open ${command.name}"
        is LocalCommand.Call -> "Call ${command.target}"
        LocalCommand.Stop -> "Stop"
        LocalCommand.Back -> "Back"
        LocalCommand.Home -> "Home"
        is LocalCommand.Scroll -> "Scroll"
        is LocalCommand.PlayVideo -> "YouTube"
        LocalCommand.HandsFreeOff -> "Microphone off"
        LocalCommand.SkipAd -> "Skip ad"
        is LocalCommand.TapLabel -> "Tap a label"
        LocalCommand.Help -> "Help"
        LocalCommand.StopListening -> "Stop listening"
        LocalCommand.TurnOff -> "${app.shilex.android.Branding.ASSISTANT_NAME} off"
    }
