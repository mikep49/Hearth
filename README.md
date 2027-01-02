<p align="center">
  <img src="docs/logo.svg" width="112" height="112" alt="Hearth logo">
</p>

<h1 align="center">Hearth</h1>

<p align="center">
  A native Android app for <a href="https://casaos.io">CasaOS</a> and <a href="https://github.com/ReCasaOS/CasaOS">ReCasaOS</a>.<br>
  Check your server, manage your apps, browse your files and open a terminal, all from your phone.
</p>

<p align="center">
  <a href="https://apps.obtainium.imranr.dev/redirect?r=obtainium://add/https://github.com/mikep49/Hearth"><img src="https://raw.githubusercontent.com/ImranR98/Obtainium/main/assets/graphics/badge_obtainium.png" height="64" alt="Get it on Obtainium"></a>
</p>

![Home, Apps, Files and Terminal in Hearth](docs/screenshots/tour.png)

## Install

Download the latest APK from [Releases](../../releases/latest) and open it on your phone. Hearth needs Android 10 or later and a server running CasaOS or ReCasaOS. The Terminal, Task manager and Tailscale page sign in over SSH, which most CasaOS installs already have.

To get updates as they come out, add Hearth to [Obtainium](https://obtainium.imranr.dev): tap the badge above on your phone, or add `https://github.com/mikep49/Hearth` in Obtainium yourself.

Sign in with your server's address (for example `192.168.1.20` or `casaos.local`) and the same login you use for the CasaOS dashboard. Hearth can also find CasaOS servers on your Wi-Fi for you. On ReCasaOS, two-factor sign-in works too: Hearth asks for the code after your password.

To use Hearth away from home, install [Tailscale](https://tailscale.com) on the server, tap **Sign in with Tailscale** on Hearth's sign-in page, and pick your server from the ones it finds. The phone doesn't need the Tailscale app.

## Features

| | |
| --- | --- |
| **Home** | Live CPU, temperature, memory, network and storage, laid out the way you like, with drive health, a Task manager and shortcuts to your apps |
| **Apps** | Start, stop, restart and update apps, change their settings or version, and read their logs live, with errors and warnings highlighted |
| **App Store** | Browse and install apps from your server's stores |
| **Files** | Browse, preview, upload, download, share and search, as a list, thumbnails or a photo gallery. Pin folders, edit text files and follow copies as they run. On ReCasaOS, deleted files go to the trash with Undo. Optionally, your servers in Android's Files app |
| **Share to Hearth** | Share photos, videos, files or text from any app to a server folder you pick |
| **Terminal** | An SSH shell with password or key sign-in, several sessions at once, saved one-tap commands, copy and paste, extra keys and a one-tap server update |
| **Servers** | Save several servers and switch between them |
| **Server report** | A PDF of your server, fastfetch style: OS, hardware, usage, drives and apps, with a summary of anything that needs a look |
| **Tailscale** | Sign in to Tailscale inside Hearth and reach your server from anywhere, without the Tailscale app or a VPN on the phone. See whether you reach the server directly or relayed, and the other devices on your tailnet |
| **Alerts** | Optional notifications when a server goes offline, storage is nearly full, an app stops or an update is out |
| **Lock** | Optional fingerprint, face or PIN lock, for all of Hearth or just the terminal and apps |
| **Widget** | Your server's stats on the home screen |
| **Shortcuts** | Terminal, Files and the Task manager from a long press on Hearth's icon, and a Quick Settings tile with your server's status and CPU load |
| **Themes** | System, light or dark, pure black, six accent colors, and an Android or One UI style |
| **Tablets** | A side rail and wider layouts on big screens, and optionally Hearth as the home screen of a tablet kept just for your server |

![The Task manager, the photo gallery, Customize Home and the Appearance page, each in a different theme](docs/screenshots/more.png)

## Security

CasaOS uses plain HTTP by default, so your password isn't encrypted on the network. Use Hearth on your home network, or connect through Tailscale, which Hearth can sign in to by itself, or a VPN such as WireGuard when you're away. ReCasaOS also serves HTTPS, but with a certificate it makes itself, which Android doesn't trust: use its `http://` address in Hearth, or give it a certificate from a trusted authority.

Your logins are stored encrypted on the phone and left out of backups, and the terminal uses SSH, which is always encrypted. Hearth has no ads, no analytics and no account of its own.

## Build it yourself

Open the project in Android Studio and press **Run**, or from the command line:

```
./gradlew :app:assembleDebug
```

Besides the Android SDK, that takes [Go](https://go.dev/dl) and the Android NDK, for the Tailscale part. See [Building](docs/how-it-works.md#building).

## Learn more

[How Hearth works](docs/how-it-works.md) explains each feature in detail, the CasaOS API calls Hearth makes and what's different on ReCasaOS, its security measures, and how to build and test it.

Found a bug or have an idea? [Open an issue](../../issues).

Hearth is an unofficial app and isn't affiliated with CasaOS, IceWhale or ReCasaOS.

## License

Hearth is released under the [MIT License](LICENSE). It ships the Google Sans Flex font, which is under the [SIL Open Font License 1.1](fonts/GoogleSansFlex-OFL.txt), and [Tailscale's open source library](https://github.com/tailscale/tailscale), which is under the BSD 3-Clause License; [its license and those of the code it uses](tailnet/LICENSES.txt) come with the source. Tailscale is a registered trademark of Tailscale Inc., which has nothing to do with Hearth.
