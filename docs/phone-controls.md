# Phone controls

**More > Phone controls** in the Android app is where phone features are switched on and set up. Each one starts off.

## Shake for flashlight

Shake the phone briskly (or chop it down twice, like Motorola's gesture) to switch the flashlight on. Do it again to
switch it off. One buzz means on, two mean off, and one long buzz means the light couldn't be switched, usually because
another app is using the camera.

It works from any screen, including the lock screen and with the app closed. A small foreground service
(`phone/ShakeService.kt`) reads the accelerometer, and `phone/ShakeDetector.kt` decides what counts as a shake: about a
third of a second in which most readings are well above gravity. A single knock, footsteps or a bump don't count. After
a shake it waits 1.2 s, so one long shake switches the light only once.

| Option | What it does |
| --- | --- |
| How hard to shake | Gentle, Normal or Firm. Gentle reacts to lighter shakes but switches on by accident more often. |
| With the screen off | Off by default. When on, the phone stays partly awake (a partial wake lock) while the screen is off so it can feel the shake. This uses noticeably more battery. When off, shakes are ignored until the screen is on. |
| Not in a pocket | On by default. Ignores shakes while the proximity sensor is covered. If shakes with the screen off never work on your phone, try switching this off: some proximity sensors misreport when the screen is off. |

The service starts again by itself after a reboot or app update. If Android stops it, opening the app starts it again.
It shows a silent notification, which Android requires for any background service. A lockdown wipe stops the service
and deletes these settings.
