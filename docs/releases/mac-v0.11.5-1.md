The first version of Tinydroid as a finished Mac app. It is an unofficial fork of [zhinea/tinydroid](https://github.com/zhinea/tinydroid) and free for noncommercial use.

    brew install --cask gitguy268/tap/tinydroid

Or take the `.dmg`: `arm64` for Apple silicon, `x86_64` for Intel. It needs macOS 12 or newer. The app is not signed by Apple, so allow it once in System Settings, Privacy & Security, Open Anyway.

## What is new

- An app with a window, menus, drag and drop, full screen and the keyboard shortcuts of a Mac. Android 11 is in it.
- OpenGL games are drawn by the graphics card, through ANGLE and Metal.
- Apps can use the microphone and the camera. Each app has to be allowed to.
- Game controllers.
- The picture has as many pixels as the monitor has for it, and follows its frame rate.

Measured on a MacBook Air with M4, 720x1280, against the test window of the original project:

| | Before | Now |
|---|---|---|
| Memory of the window, home screen | 38 MB | 25 MB |
| Memory of the window, moving list | 125 MB | 32 MB |
| Processor, window and device, moving list | 39% of a core | 45% of a core, for a quarter more pictures |

The first picture is there 0.3 seconds after the start.

## Not there

Recording video, location, sensors, Bluetooth, NFC, Google's services, Vulkan. Nobody has used it on a real Intel Mac or with a real game controller yet, and the camera and the microphone were tested with a made-up picture and tone. [All limitations](https://github.com/Gitguy268/tinydroid/blob/mac/docs/usage.md#limitations)
