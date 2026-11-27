# Phone controls

**More > Phone controls** in the Android app is where phone features are switched on and set up. Each one starts off.
The background ones (shake for flashlight, twist for camera) share one small foreground service, which runs only while
at least one of them is on.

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
| Turn off by itself | Never, 30 s, 1 min (default) or 5 min. Only a light a shake switched on turns itself off; one switched on from quick settings stays on. Turning it off any other way cancels the timer. The timer works with the screen off too (it holds the phone awake for just that wait). |
| Shake with the screen off | Off by default. When on, the phone stays partly awake (a partial wake lock) while the screen is off so it can feel the shake. This uses noticeably more battery. When off, shakes are ignored until the screen is on. |
| Not in a pocket | On by default. While the proximity sensor is covered, a shake won't switch the light **on**. Switching it **off** always works, since that's harmless: some phones' proximity sensors (Samsung's touchscreen-based one) report "covered" while the screen is off. If shakes with the screen off never switch the light on, try switching this option off. |

The service starts again by itself after a reboot or app update. If Android stops it, opening the app starts it again.
It shows a silent notification, which Android requires for any background service. A lockdown wipe stops the service
and deletes these settings.

## Twist for vault camera

Twist your wrist quickly twice, like turning a door handle (out, back, out), to open the vault camera. A short buzz
confirms it. `phone/TwistDetector.kt` reads the gyroscope: each turn must be faster than about 290 degrees a second
about the phone's long axis, clearly faster than any tumbling about the other two (so a shake or a chop doesn't
count), the turns must alternate, and three must land within 1.2 s. After a twist it rests 2 s.

Android doesn't let a background service open a screen by itself, so how the camera appears depends on the phone:

| Phone state | What happens |
| --- | --- |
| Locked, or screen off (with the screen-off option on) | The camera opens straight over the lock screen and turns the screen on. |
| S.A.F.E open | The camera opens at once (S.A.F.E then locks, as it does whenever it leaves the screen). |
| In use, in another app | A banner appears ("Vault camera, tap to open"). It goes away after 15 s. |

The camera opened this way (`QuickCameraActivity`) has no key and can't open the vault: it only adds photos and videos,
encrypted with the public key, and S.A.F.E stays locked. It isn't in the recent apps and closes as soon as it leaves the
screen. Opening over the lock screen uses Android's full-screen notification permission, which sideloaded apps have by
default; if Android 14+ has taken it away, the tile says so and links to the setting.

| Option | What it does |
| --- | --- |
| Twist with the screen off | Off by default. When on, the phone stays partly awake to feel the twist with the screen off (more battery). When off, twisting works once the screen is on, including the lock screen. |

## Shake to lock

Shake the phone while S.A.F.E is open and it locks at once (a buzz confirms it), for when someone takes the phone out
of your hand. It uses the shake strength set for the flashlight. It listens only while the unlocked app is on screen,
so it uses no battery otherwise and needs no background service. While it is listening, a shake locks the app and does
not switch the flashlight.
