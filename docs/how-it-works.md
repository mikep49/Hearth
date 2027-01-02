# How Hearth works

The details behind each feature, how Hearth talks to CasaOS and ReCasaOS, and what it does to keep your server safe. For a quick overview, see the [README](../README.md).

Hearth runs on Android 10 or later, phones and tablets.

- [Features in depth](#features-in-depth)
- [How it talks to CasaOS](#how-it-talks-to-casaos)
- [ReCasaOS](#recasaos)
- [Security](#security)
- [Building](#building)
- [Code layout](#code-layout)

## Features in depth

### Servers and sign-in

- Sign in with the server address and your CasaOS login. Tokens are encrypted with an Android Keystore key and refreshed automatically.
- On a ReCasaOS account with two-factor sign-in, Hearth then asks for the 6-digit code from your authenticator app, or one of your recovery codes (**Use a recovery code**). The code has to be entered within 5 minutes of the password; after that, the password is asked for again.
- The sign-in page looks for CasaOS servers on your Wi-Fi when it opens, or when you tap **Find servers on this network**. It tries `casaos.local` and every address on the phone's subnet (at most 254) on port 80. Tap a result to fill in the address. If it finds exactly one and you haven't typed anything, it fills it in for you.
- **Sign in with Tailscale** on the same page is for a server that isn't on your Wi-Fi: see [Tailscale](#tailscale). Once you're signed in, Hearth looks for CasaOS on your tailnet's devices too, and lists what it finds with the others.
- You can save more than one server. Each one keeps its own encrypted login. Switch servers from the bar under the greeting on Home or from Settings, where you can also add and remove servers. A signed-out server opens the sign-in form already filled in.
- **Sign out** ends the current login but keeps the server in your list. It also forgets that server's SSH password and key, its widget reading and every login saved in the in-app browser.

### Home

- A greeting for the time of day, then a bar with the server's address that says **Connected** in green while the server answers and **Offline** in red when it can't be reached. Tap the bar to switch servers.
- Square tiles for the processor's load, its temperature, memory and storage, then cards for CPU history, network throughput, memory and drives. They update every 2.5 s, and only while the screen is visible. The temperature tile is green below 65°C, amber from there and red from 80°C.
- **App shortcuts**, last on Home as it comes, opens apps with a tap, in Hearth or the browser as **Open apps in** says. A stopped app is greyed out, and tapping it offers **Start**. When the apps don't all fit, the last place says how many more there are and opens the Apps tab. Until you choose, it shows every app with a web page, in the server's order, and apps you install later too. **Choose apps** on the widget in Customize Home lists them to tick or untick, and Home shows the ticked ones in the order you ticked them; **Show all** goes back to every app, with **Undo**. Each server keeps its own choice, even when servers share a layout, and removing a server drops it. The list of apps is read every 10 s, and only while the widget is on Home and Home is showing. The widget is left out on a server with no apps to open.
- **Customize Home**, at the bottom of Home and in Settings › Appearance, arranges the tiles and cards. Touch and hold one to drag it (holding it at the top or bottom edge scrolls the page), take it off with its minus button, put it back from the list underneath, and tap its size to change it. A widget is left out on a server that has no reading for it, such as the temperature on some machines. The arrangement survives sign-out.
- **Small** is a square tile, two to a row; one with no other beside it fills its row. **Medium** is as wide as the page. **Large** is taller too: the processor graph more than doubles in height, and the network card gives download and upload a graph each. The CPU, temperature, memory and storage tiles come small or medium, the processor graph, the network card and App shortcuts in all three sizes, and the memory bar and the drives list are always medium. App shortcuts shows four icons when small, a row of apps with their names when medium (as many as fit across), and every app when large.
- With more than one saved server, **Own layout for this server** in Customize Home gives the server you're on its own copy of the arrangement to change by itself. Otherwise your servers share one. Turning the switch off drops the server's own arrangement, and the message that follows has **Undo**, as **Reset** does. Removing a server drops its arrangement too.
- The **Storage** card (**Drives** in Customize Home) lists each drive: its model, type (HDD, SSD or USB), size and temperature, whether its SMART self-check passes, and how full each of its volumes is. It refreshes every minute, since CasaOS checks every drive to answer. CasaOS reports a drive it can't check (for example when `smartctl` isn't installed) as passing, so "Healthy" means no failure was reported. USB drives and the system drive have no health badge. On servers without this information, Home shows the storage total instead.
- The **Processor** graph covers the last two minutes. Its scale follows the load, so a quiet server isn't a flat line: the top is 5%, 10%, 20%, 50% or 100%, the smallest that fits the highest reading with room to spare.
- Tap the Processor card or the CPU tile to open the **Task manager**: the same graph over the last five minutes with the average and the peak, memory, and every app's CPU and memory, busiest first. Tap a column title to sort by app name, CPU or memory. An app with several containers opens to show each one.
- CasaOS only reports whole-server totals, so the Task manager reads each app's use from `docker stats` over SSH. It uses your sign-in from the Terminal tab: until Hearth closes after you sign in there, and from then on if you use an SSH key or turn on **Remember password**. If your account isn't in the `docker` group, it runs the command with `sudo`. With a key there's no password to give `sudo`, so that only works if `sudo` doesn't ask for one; otherwise add your account to the `docker` group. Hearth only reads this while the Task manager is open, and closes its SSH connection when you leave it.

### Apps

- Lists installed apps with their status. Stopped apps are grayed out. Each app can be started, stopped or restarted, and you can open its web UI or view its logs. Search filters the list. Apps with several containers get a chip per container. The list is read again every 8 seconds while it's open; pull down to read it now.
- **Logs** opens an app's container logs full screen. They update every 3 seconds while the page is open (pause to read), and reach back 500, 2,000 or 10,000 lines. Search shows only the lines that match. Copy puts them on the clipboard (the newest 300,000 characters if there are more), and Share sends them as a text file. Terminal color codes are removed.
- **Open:** the app's web UI opens inside Hearth or in your browser, depending on the choice in Settings.
- **Settings** (below Logs in an app's details) shows the same container settings as the CasaOS dashboard: image and tag, name, icon, web UI address, network, ports, volumes, environment variables, devices, command, privileged mode, memory limit, CPU shares, restart policy and capabilities. Passwords stay hidden until you tap them. The pencil edits these settings in a form, and **Edit as YAML** in the menu edits the whole compose file. CasaOS checks your changes before saving (including ports already in use), then restarts the app with them.
- **Version** shows which image tag the app runs and lists the tags its image has, newest first. Docker Hub tags also show dates and sizes. Search finds older tags, or you can type any tag. Tap one to switch the app to it.
- **Update:** when CasaOS has an update for a store app, the row is highlighted and **Update** installs the version the App Store ships.
- **Uninstall** is at the bottom of an app's details and in its long-press menu. You choose whether its data in `/DATA/AppData` is deleted too.
- **App Store** (top of Apps) lists the apps your server's stores offer, with search, categories, screenshots and descriptions, and installs them. Pull down to read the list again.
- **Create app** (long-press an app, or the button in the in-app browser's top bar) puts an app's web UI on your home screen with its icon. It opens full screen in its own window, like a native app.
- **Saved logins** (Settings › Apps) lists the apps opened in Hearth that keep you signed in, with a button to sign out of each one or all of them. Hearth keeps the login an app saves (its cookies and site data), not your password. Each app's address and port gets its own WebView profile, so apps on one server don't share logins. Phones whose WebView is too old for profiles share one set for every app, which can only be removed all at once. Turn off **Remember logins** to be signed out of an app whenever you close it. Under **Terminal**, the page also lists the SSH login saved for each server you're signed in to (its username and address, and whether a password or key is saved, never the password itself). Removing one forgets the username, password and key, and closes the terminal if it's connected.
- **Strict browsing** (Settings › Security & privacy, off by default) stops apps opened in Hearth from using cookies of other sites they embed, and from loading plain-HTTP images or media into an HTTPS page. An app that relies on either may not load fully with it on, so turning it on asks first. Apps opened over plain HTTP still load.

### Files

- Browse `/DATA`. Photos, videos, songs and text files preview inside Hearth. Pinch or double-tap a photo to zoom in where you touch, then drag to look around. Other files open in an app you pick.
- The sort button orders a folder by name, size or date modified. Tap the same choice again to reverse it. Hidden files (names starting with a dot) are hidden unless you turn on **Show hidden files** there.
- The button beside it switches between a list and thumbnails, and Hearth remembers the choice. CasaOS doesn't make thumbnails, so Hearth draws its own and caches them, at tens of KB each:
  - Most cameras save a small preview inside each JPEG. Hearth reads just the first 72 KB of the photo (an HTTP range request) and uses that preview when it's sharp enough for the tile.
  - Otherwise, on Wi-Fi, it downloads the whole photo, up to 20 MB. Bigger photos keep their icon, unless they're JPEGs with a preview.
  - On mobile data (or a Wi-Fi network Android counts as metered, like a phone's hotspot), **Thumbnails on mobile data** in Settings, under **Files**, decides. **Small** (the default) uses only the previews inside JPEGs, **Full** behaves as on Wi-Fi, and **Off** downloads nothing, though thumbnails made earlier still show. Through a VPN such as Tailscale it's the network underneath that counts. Back on Wi-Fi, blurry thumbnails are sharpened.
- The gallery button at the top shows every photo in the open folder and the folders inside it, newest first and grouped by month: at the top of Files, that's every photo on the server. The month is when the file last changed, since CasaOS doesn't read the date a photo was taken. Tap a photo to see it full screen and swipe sideways for the next; when zoomed in, drag the photo to its edge, then swipe again. Long-press to select photos to copy, move or delete. Hidden folders are skipped unless hidden files are shown, and so is `/DATA/AppData`, where apps keep thousands of covers and icons, unless you open the gallery from inside it.
  - Finding the photos means walking the folders, as search does, so Hearth remembers what it found for the last four folders. Opened again within 10 minutes, the gallery shows them as they were. After that, or after uploads, copies, moves or a pull to refresh in Files, it shows them straight away and looks again in the background. A search of the server in the last 10 minutes stands in for the walk. Renames and deletes made in Hearth are followed without looking again, and pull to refresh in the gallery looks again at once.
- Each item's ⋮ menu has **Select**, **Details**, **Open with…**, **Share**, **Download**, **Rename**, **Copy to…**, **Move to…** and **Delete**, and a folder's has **Pin**. Downloads go to `Downloads/Hearth` and don't need storage permission. To copy or move, browse to the destination and tap **Paste here**. Nothing there is replaced: an item whose name is taken stays where it is, and stays ready to paste somewhere else.
- **Pinned and recent folders:** the pin button at the top lists the folders you pinned and the last 8 you opened, to jump straight to one. It also pins or unpins the open folder. Each server keeps its own. Renaming or moving a folder in Hearth keeps its pin; a pinned folder that's gone offers **Unpin** when it can't be opened.
- **Details** shows an item's size (with the exact number of bytes), type, when it last changed and its full path, with **Copy path**. For a folder, the server adds up the size of everything in it and counts what's in it, which takes a moment for a big folder.
- **Copying and moving** happen on the server. A progress bar follows them, from the reports the server's message bus sends the CasaOS dashboard every 3 seconds, and the folder shows the items once they're done (CasaOS hides them until then). If those reports can't be had, Hearth looks at the folder every 3 seconds instead. CasaOS can't stop a copy once it has started, so the bar has no ✕.
- **Editing text:** a text file up to 256 KB opens in the preview with a pencil that edits it. **Save** first checks that nothing else changed the file since you opened it, and asks before saving over such changes. Only UTF-8 text can be edited, since the server takes the new contents as text; Windows line endings are kept. CasaOS writes the new contents over the file in place, keeping its permissions; ReCasaOS writes a new file and swaps it in, so an interrupted save leaves the old one.
- **Delete** on ReCasaOS moves items to the trash of their disk, where the server keeps them for 30 days, and the message saying so has **Undo**. Later, the ReCasaOS dashboard's Trash puts them back. What can't go to the trash (an item on a read-only or network disk, or anything deleted by an account that isn't the server's owner) is deleted for good once you agree. CasaOS has no trash, so there Hearth asks first and deletes for good.
- To work on several items at once, long-press one (or pick **Select** in its menu), then tap the others. **Select all** is at the top, and **Copy**, **Move** and **Delete** are at the bottom. It works in search results too, so you can gather items from different folders. Back or ✕ clears the selection.
- **+** uploads photos, videos or any files from the phone, and makes new folders. If an uploaded file's name is already taken, you choose to skip it, keep both or replace it. If the phone reports the wrong size for a file (one still being saved, say), Hearth measures it and tries once more. If the size is still wrong, the upload fails and nothing on the server is replaced.
- Downloads and uploads keep going when you leave Hearth or the phone sleeps, and ✕ on the progress bar cancels one. If notifications are allowed, a notification shows the progress with a **Cancel** button, and another says how the transfer ended if Hearth wasn't on screen. Android 15 and later stop a transfer that has run in the background for six hours.
- **Open with…** and **Share** download a copy to the phone first. If that finishes while you're away from Hearth or on another tab, the app picker opens when you're back on Files (after unlocking, if Hearth locked meanwhile). Copies are deleted after 24 hours.
- **Search** covers the whole server. CasaOS has no search API, so the first search walks the folders under `/DATA` in the background, and later searches filter that list as you type. Results from the open folder come first, then everywhere else. The walk stops at 100,000 items and shows the best 300 matches. Pull to refresh rescans.

### Share to Hearth

- Hearth is in other apps' **Share** menus (Gallery, Photos, Downloads, the Files app and so on). Share one or several photos, videos or files, pick a server and a folder, and tap **Upload here**. The share screen closes and the upload carries on in the background, with the same progress notification and **Cancel** button as uploads from Files.
- It starts in the folder the last share to that server went to, or `/DATA`. The folder button beside the path makes a new folder there and opens it. With more than one server signed in, the servers are listed at the top.
- Nothing on the server is replaced: a name already in the folder gets a number, as **Keep both** does in Files (`photo (1).jpg`).
- Shared text with no file, such as a note or a link, is saved as a `.txt` file named after its subject, or after when it was shared.
- Android lets Hearth read what was shared only while the share screen is open, so **Upload here** opens every file first. Most apps hand over the file itself. One that only hands over a stream of unknown length (and shared text) is copied to Hearth's cache first, and the copy is deleted as soon as it's open, so it takes no space once the upload is done.
- Signed out, the share screen offers to open Hearth to sign in. With the app lock on, it asks for your fingerprint or PIN first. Hearth only takes `content:` links from other apps, never `file:` links or its own files.

### Android Files

- Off until you turn on **Show in Android Files** in Settings, under **Android**. Then each server you're signed in to shows in the Files app's side menu as **Hearth**, with the server's address under it, and in the file pickers other apps open (for example to attach a file, or to choose a backup folder).
- Browse `/DATA`, open files in other apps, copy files to and from the phone, rename, delete, move and make new folders. Photos get thumbnails, made the same way as in Hearth and following the same **Thumbnails on mobile data** choice. Hidden files follow Hearth's **Show hidden files** choice.
- Opening a file doesn't download it first. Hearth reads just the parts the other app asks for (HTTP range requests), so a video can start playing and a zip can be opened without fetching the whole file.
- Deleting moves the item to the trash on ReCasaOS, and deletes it for good on CasaOS, which has no trash. The Files app can't ask about what the trash won't take, so that stays where it is and the delete fails; delete it in Hearth instead.
- Copying or moving within one server happens on the server, like **Paste here** in Hearth. Between two servers, the Files app copies through the phone.
- A file another app saves to the server is written to the phone first and uploaded when the app closes it. Hearth tries the upload three times. If it still fails, the file is saved to `Downloads/Hearth` on the phone instead, and a message says so.
- A save stays on the phone until it's on the server or in `Downloads/Hearth`. If Android ends Hearth before the upload is done, Android starts it again in the background to finish, when it next runs background work with a network connection (often some minutes later), and opening Hearth finishes it right away. If Hearth was ended while the other app was still writing, the next time Hearth runs it uploads what was written, once the file has gone two minutes without changing.
- **The app lock and the Files app don't mix**, since the Files app can't ask for your fingerprint or PIN. Turning on **Lock Hearth** turns off Show in Android Files, and the switch stays unavailable while the lock is on. Turning the lock off later doesn't turn it back on.
- Signing out of a server removes it from the Files app. Turning the switch off removes Hearth entirely, and links other apps saved to server files stop working.

### Terminal

- A shell on the server over SSH. Most CasaOS installs already run an SSH server. If connecting fails, install one on the server with `sudo apt install openssh-server`.
- Sign in with a **password** or an **SSH key**, which also works on servers that don't take passwords. **Create a key** makes an Ed25519 key on the phone: copy its public key and add it as a line of `~/.ssh/authorized_keys` on the server. **Import a key** takes a private key you already use, pasted or picked as a file, in the formats OpenSSH and PuTTY write (Ed25519, ECDSA or RSA), with its passphrase if it has one. Each server keeps its own key.
- The terminal has color and scrollback. Drag or fling to scroll back, and tap the arrow to jump to the latest output. In full-screen programs such as `less`, `nano` or `htop`, scrolling goes to the program instead.
- **Copy:** touch and hold a word to select it, then drag the handles to select more (holding one at the top or bottom edge scrolls). The menu that appears has **Copy**, **Paste** and **Select all**. **Copy all output** in the ⋮ menu copies the whole session, up to the newest 300,000 characters.
- **Paste:** the button at the top, or touch and hold an empty spot. With a keyboard attached, Ctrl+Shift+C and Ctrl+Shift+V copy and paste.
- Two rows of extra keys (Esc, Tab, Ctrl, Alt, arrows, Home, End, Page up and down, and `/ - | ~`). Ctrl and Alt apply to the next key. Arrows and the page keys repeat while held.
- Pinch to change the text size, or use **Bigger text** and **Smaller text** in the ⋮ menu. The size is remembered.
- While the keyboard is open, the title shrinks to one line to leave more room for the terminal.
- **Snippets:** a row of saved commands above the extra keys. Tap one to run it. One with **Run straight away** turned off is only typed, for you to finish, such as `docker restart ` followed by a container's name, and the keyboard comes up. Touch and hold a snippet to change, move or delete it, and tap **+** to add one. A name is optional: without one, the button shows the command. A snippet can hold several lines, each entered in turn. Hearth starts you off with `docker ps`, `df -h`, `free -h` and **Restart a container**. Snippets are the same for every server. **Hide snippets** in the ⋮ menu hides the row.
- **Several sessions:** **New session** in the ⋮ menu opens another shell on the same server with the same sign-in, up to five at once. Each is its own SSH connection with its own screen and scrollback. With more than one open, tabs show under the title (in place of the address while the keyboard is open). A tab's dot pulses when its session prints something while another is shown, and turns red when its shell ends. Close a session with the × on its tab or **Close this session** in the ⋮ menu. A new session takes the lowest free number.
- **Update server** (⋮ menu) runs `sudo apt update && sudo apt upgrade -y`.
- Sessions keep running while you switch tabs. **Disconnect** (⋮ menu) closes them all and goes back to the sign-in form.

### Tailscale

**Hearth's own Tailscale.** Hearth can be a device on your tailnet by itself, so the phone needs neither the Tailscale app nor its VPN:

- Tap **Sign in with Tailscale** on the sign-in page or in Settings › Tailscale. Tailscale's own page opens in a browser tab over Hearth, where you sign in the way you always do. Hearth never sees that login. Then Hearth is listed among your devices as `hearth-` and the phone's model, and if your tailnet has an admin approve new devices, it waits for that.
- From then on, Hearth reaches addresses on your tailnet through it: `100.x` addresses, `.ts.net` names, and the short names of your devices, such as `casaos`. That goes for all of Hearth: Home, Apps, Files with its previews and videos, the terminal, apps opened inside Hearth, widgets and alerts. Everything else connects as before, and nothing outside Hearth uses it. It works next to another VPN, or next to the Tailscale app.
- The server itself has to be on the tailnet. A server that's only reachable through another device's subnet router isn't supported; the Tailscale app does that.
- The phone's browser isn't on the tailnet, so while only Hearth is, apps open inside Hearth whatever **Open apps in** says, and files you download from them are saved by Hearth in `Downloads/Hearth`.
- It's made to go easy on the battery. Nothing of it runs until you sign in. After that it connects when something in Hearth needs it, which takes a second or so, and disconnects a few seconds after Hearth leaves the screen, unless a transfer or a terminal is still open.
- A sign-in lasts as long as your tailnet says, 180 days unless you changed it. When it ends, Hearth says so and offers to sign in again. To avoid that, turn off key expiry for the device in Tailscale's admin console.
- **Sign out** in Settings › Tailscale takes Hearth off the tailnet and deletes its login from the phone. Signing out of a CasaOS server doesn't.
- After that, Hearth doesn't connect to the servers you had saved by their `100.x` or `.ts.net` address, unless the Tailscale app takes it there. Without Tailscale, another machine could be at that address and would be sent your login. That goes for the terminal and for apps opened inside Hearth too: a page of theirs that's still open is closed, and no other `http://` address on a tailnet opens there either. To have Hearth connect anyway, for example because your router is on the tailnet, remove the server and add it again. Servers with an `https://` address are left out of this, since their certificate shows who they are. Apps on them with an `http://` address aren't.

**The Tailscale page:**

- **Settings › Tailscale** shows how Hearth reaches the server, Hearth's own Tailscale, the Tailscale app on this phone, and Tailscale on the server. The row in Settings says whether Hearth is signed in or the Tailscale app is on, with the Tailscale address.
- The card at the top says whether Hearth reaches the server through Tailscale, on your local network or some other way. It goes by the address you signed in with: a `100.x` Tailscale address, a `.ts.net` name, or a name that looks up to one, counts as Tailscale. Through Tailscale, it also says whether the phone and the server talk directly or through one of Tailscale's relays, which is slower. If the address is a Tailscale one and Tailscale looks off on the phone, it says so.
- **Tailscale app:** whether it's on, the phone's Tailscale addresses, its name on the tailnet, how much it has sent to and received from the server, and a button that opens the Tailscale app. The Tailscale app shares nothing with other apps, so Hearth reads the addresses from Android's VPN state. The name and the figures come from the server, so they need the sign-in below.
- **Server:** whether Tailscale is connected, stopped or signed out, the server's name, Tailscale addresses and MagicDNS name (tap one to copy it), the tailnet, whether the server uses or offers an exit node, the subnets it shares, when its sign-in expires, the Tailscale version, and any problems Tailscale reports. **Other devices** lists the rest of the tailnet with each device's address and whether it's online. Tap a device to copy its address.
- CasaOS knows nothing about Tailscale, so the server's side is read with `tailscale status --json` over SSH. Like the Task manager, it uses your sign-in from the Terminal tab, until Hearth closes or for good with an SSH key or **Remember password**. Hearth looks for Tailscale installed on the server itself first, then for a running Docker container whose image is Tailscale's (how the app from an app store runs), using `sudo` for Docker if your account isn't in the `docker` group. It reads every five seconds while the page is open, and closes its SSH connection when you leave it.
- Apart from signing Hearth in and out, the page only shows things. It doesn't turn Tailscale on or off, in the Tailscale app or on the server.

### Server report

- **Settings › Server report** saves a PDF about the server in `Downloads/Hearth` (for example `Hearth report - casaos - 2026-12-19 14.30.pdf`) and offers to open it in the phone's PDF viewer. It takes a few seconds: network speeds need two readings a second apart, and CasaOS runs `smartctl` to read the drives.
- The first page starts with an overview in the style of fastfetch: Hearth's flame where fastfetch has the distribution's logo, then `user@hostname` and lines for the OS, machine, kernel, uptime, packages, shell, CasaOS version, CPU, GPU, memory, swap, system disk, local IP addresses, network speed, load, processes, apps and Docker version.
- **Summary** says how the server is doing, worst first: a failing drive, a volume over 90% (or 97%) full, a hot CPU (80°C, or 90°C) or drive (55°C), CPU or memory over 90%, a load average above the number of cores, swap over half used, failed systemd services, apps that aren't running, app updates, and a pending restart for updates. With no problem it says everything looks healthy. Then come **Resources** (usage bars), **Storage** (each drive with its health, temperature and volumes) and **Apps** (each app's status, image and whether an update is out).
- The OS, kernel, uptime, load, swap, packages, addresses and failed services aren't in CasaOS's API, so they're read over SSH with a short POSIX `sh` script, using your sign-in from the Terminal tab like the Task manager. Without one, the report is made from CasaOS's API alone and says what's missing. The SSH connection is closed once the report is made.

### Alerts

- Off until you turn on **Alerts** in Settings › Notifications. On Android 13 and later, turning them on asks for permission to show notifications. Each kind can be turned off on its own, there or in Android's notification settings.
- Hearth checks every server you're signed in to about every 15 minutes, even when it's closed, as long as the phone has a network connection. Android may check less often to save battery.
- **Server offline**: after two checks in a row fail, so one dropped request doesn't alert. That includes when your phone is off the server's network. When the server answers again, the alert changes to "back online" and goes away after an hour.
- **Storage almost full**: when total storage or a drive's volume reaches 90%. It alerts again only after dropping below 85%. Each drive's volumes are read at most every 6 hours, since that makes CasaOS run `smartctl`, which can wake sleeping disks. The total is checked every time.
- **App stopped**: when an app that was running is found stopped, or is still restarting at the next check (it keeps crashing). Stopping, restarting, updating or changing an app's settings from Hearth doesn't count for the next hour. Stopping it from the CasaOS dashboard does. Apps already stopped when alerts are turned on aren't reported.
- **App updates**: once for each new update, grouped into one notification.
- Each problem is reported once, not at every check. Tapping an alert opens its server on Home, or on Apps for app alerts. Names of servers and apps don't show on a locked screen. Signing out of a server clears its alerts.

### Lock

- **Lock Hearth** (Settings › Security & privacy) uses the phone's own screen lock (fingerprint, face, PIN, pattern or password), so Hearth stores no PIN of its own. On Android 10 the phone's own lock page does the asking. The switch is disabled if the phone has no screen lock.
- When the lock is on, Hearth starts locked. It locks again after you leave it, either right away, after 1 minute (the default) or after 5 minutes. Moving between screens or rotating the phone doesn't lock it.
- Apps opened from home screen icons are behind the same lock. Hearth's screens are hidden in Recents while the lock is on (Android 13+).
- The lock screen covers the app without closing it, so a terminal session or upload keeps running underneath. Open dialogs, sheets and menus are hidden while locked, and are back as you left them after unlocking. A keyboard connected to the phone can't reach anything under it either.
- **Lock Terminal** and **Lock apps** are locks of their own, for the terminal and for apps opened in Hearth (home screen icons included). They work with or without Lock Hearth. Each asks when you open what it guards, and again after you close it or leave Hearth for a minute. A shell keeps running while the terminal is locked.
- With **Lock Terminal** on and a password or key saved, your fingerprint, face or PIN stands in for the password: the Terminal tab shows the saved login with a **Connect** button, which asks and then signs in. **Change sign-in details** asks and opens the sign-in form. With a shell already open, or nothing saved, the tab asks as soon as you open it. While either lock is on, the terminal or app it guards is hidden in Recents (Android 13+).
- Unlocking Hearth while the terminal or an app is in front unlocks that too, so you aren't asked twice in a row.
- Turning a lock on or off asks for your fingerprint or PIN first.

### Widget

- Shows your server's status, CPU load, RAM usage and storage. At 1×1 and 2×1 it shows just the numbers, larger sizes add bars (one stat on its own gets a large number), and 3×2 and up add CPU cores, temperature and the amount of memory and storage used.
- Each widget has its own settings: which of status, CPU, RAM and storage it shows, its theme (the app's, Light, Dark or OLED black) and its text size. Larger text needs a larger widget for the same detail. Showing only the status gives a large Online or Offline with the time of the last reading.
- Each widget can show any saved server or follow the app.
- To open a widget's settings, tap the server name on it, long-press it and pick its settings (Android 12+), or go to Settings → Home screen widgets in Hearth.
- It refreshes every 30 minutes, when you leave Hearth, and when you tap its refresh button. If the server can't be reached, it keeps the last reading and marks it offline.

### Shortcuts and Quick Settings

- Long-press Hearth's icon for **Terminal**, **Files** and **Task manager**, or drag one to the home screen. Each brings Hearth back as you left it and opens that page on the server that's open, closing anything open over the tabs. A shell open in the terminal keeps running. Signed out, they open the sign-in page.
- The **Server status** tile for Quick Settings (add it from the pencil in Quick Settings) shows the open server's name, and **CPU 23%** while it's online or **Offline** when it can't be reached. It's lit while the server is online. It reads the server only while Quick Settings is open, every 5 seconds, and shares the readings the widget keeps. Tapping it opens Hearth on Home, after unlocking the phone if it's locked.
- On Android 15 and later Android cuts off Hearth's network while it has been in the background a while, and Quick Settings doesn't count as using it. Then the tile reads the server through a short background job, which Android lets through.

### Themes

- Everything about the look is on one page, Settings › Appearance.
- **Nickname** sets the name in the Home greeting and Settings profile. It is saved on the phone for every server and survives sign-out. Leave it blank to use the current server's CasaOS username.
- System, Light or Dark.
- Six accents: Ember, Ocean, Forest, Violet, Rose, and Dynamic, which uses your wallpaper colors on Android 12+.
- A pure black mode for OLED screens.
- Two styles, with the same colors either way. **Android** follows Material, as on a Pixel: a tab bar across the bottom, and lists whose rows sit a little apart. **One UI** follows Samsung's phones: the tabs float in a pill, each list joins into one card with thin lines between its rows, and switches are plain with a white thumb.
- The choice is remembered and survives sign-out.
- **Customize Home**, on the same page, picks, orders and sizes what Home shows (see [Home](#home)).
- Text uses [Google Sans Flex](https://github.com/googlefonts/googlesans-flex), shipped with the app under the SIL Open Font License 1.1 ([`fonts/GoogleSansFlex-OFL.txt`](../fonts/GoogleSansFlex-OFL.txt)). Monospace text and the widget use the phone's fonts.

### Tablets and landscape

- On screens 600dp wide or more (tablets, and phones turned on their side) the tabs move from the bottom bar to a rail down the side. In the One UI style the pill moves there instead, standing on its end.
- On wide screens Home fits four small widgets to a row, and from 840dp it puts the medium and large ones in two columns.
- Apps and the App Store show two or three cards per row when there's room. Files, Settings and the forms stay in a centred column no wider than 720dp. Logs, the terminal and web pages use the full width.
- Content keeps clear of a camera cutout at the side of the screen.

### Home screen

- For a tablet kept just for your server, on the wall or on a desk. Turn on **Use as home screen** in Settings, under **Android**, and Android asks whether to make Hearth the default home app. After a yes, Hearth opens when the tablet starts and whenever you press Home, in place of the usual launcher.
- Off until you turn it on, and until then Android doesn't list Hearth among the home apps.
- As the home screen there is one Hearth. Tapping an alert shows it there, on the alert's server. Back does nothing from its main pages and its lock page, and still closes the pages opened over them. Home goes back to the Home tab and closes any page open over it, an app open in Hearth too, as other home screens go back to their main page. Pressed in another app, Home brings Hearth back as you left it, and pressed again goes to the Home tab. Home also closes a file picker Hearth opened.
- There's no app list. **Android settings**, under the switch and on the sign-in page, opens Android's settings, which lead to the other apps (Apps) and to Wi-Fi. Notifications and quick settings still pull down from the top.
- To stop, turn the switch off: Hearth closes and Android goes back to the home app it had. Picking another home app in Android's settings (Apps › Default apps) does the same, and Hearth turns its switch off the next time it opens.
- If Android won't ask (after **Don't ask again**), the switch opens Android's Default home app page, where you can pick Hearth yourself.
- An update keeps the choice. The app lock works as usual: the home screen starts locked.

## How it talks to CasaOS

| Feature | Endpoint |
| --- | --- |
| Login / refresh | `POST /v1/users/login`, `POST /v1/users/refresh`; ReCasaOS's second step `POST /v1/users/2fa/verify` |
| Finding servers | `GET /v1/users/status` (needs no login), falling back to a `<title>CasaOS` or `<title>ReCasaOS` check on `GET /` |
| Stats | `GET /v1/sys/utilization` |
| Drives | `GET /v1/disks`, `GET /v1/disks/usb` |
| Version in Settings | `GET /v1/users/status` to tell ReCasaOS from CasaOS, then `GET /v1/sys/version/current` (CasaOS) or `GET /v1/sys/version` (ReCasaOS's release) |
| Apps | `GET /v2/app_management/compose`, `PUT .../compose/{id}/status`, `GET .../compose/{id}/logs` |
| App settings | `GET /v2/app_management/compose/{id}` with `Accept: application/yaml`, `PUT .../compose/{id}?check_port_conflict=true` with the YAML |
| App version | Switching writes the new tag with the app settings call above. App Store version: `GET /v2/app_management/apps/{id}/stable`; update: `PATCH /v2/app_management/compose/{id}` |
| Files | `GET /v1/folder?path=`, `GET /v1/file?path=` (with a `Range` header for Android Files and for the start of a photo, see Files above); new folder `POST /v1/folder`, rename `PUT /v1/file/name`, delete `DELETE /v1/batch` with the paths as a JSON list, copy / move `POST /v1/batch/task` (progress from the WebSocket `GET /v2/message_bus/event/casaos?names=casaos:file:operate`), save a text file `PUT /v1/file` with `{path, content}`, folder size and item count `GET /v1/folder/size` and `/v1/folder/count`, upload `POST /v1/file/upload` (1 MB chunks, like the dashboard) |
| App Store | `GET /v2/app_management/apps`; install: `GET .../apps/{id}/compose` (YAML), then `POST /v2/app_management/compose?check_port_conflict=true`; uninstall: `DELETE .../compose/{id}?delete_config_folder=` |
| Power | `PUT /v1/sys/state/{restart\|off}` |
| Server report | `GET /v1/sys/utilization` (twice, a second apart), `GET /v1/disks`, `GET /v1/disks/usb`, `GET /v2/app_management/compose` and the version calls above |
| Alerts | `GET /v1/sys/utilization` and `GET /v2/app_management/compose` at each check, `GET /v1/disks` and `/v1/disks/usb` at most every 6 hours |

CasaOS expects the raw JWT in the `Authorization` header (no `Bearer`). Endpoints were taken from the CasaOS source and OpenAPI specs. A video handed to the player gets its token after a call to `GET /v1/users/current`, which needs signing in, so an expired token is refreshed first.

**Image versions:** CasaOS can't list an image's versions, so the phone asks the image's registry directly. It uses Docker Hub's API (`hub.docker.com/v2/repositories/…/tags`), or the standard registry API (`/v2/<name>/tags/list`, with an anonymous token) for ghcr.io, lscr.io, quay.io and others. Only public images can be listed, and the CasaOS login is never sent to a registry.

**Terminal:** Hearth doesn't use CasaOS's web terminal (`/v1/sys/wsssh`), because that sends the SSH password in the URL over plain HTTP. It connects straight to the server's SSH port with [JSch](https://github.com/mwiede/jsch) (with [Bouncy Castle](https://www.bouncycastle.org/) for Ed25519 keys, which Android lacks before 13) and draws the terminal with Termux's [terminal-emulator](https://github.com/termux/termux-app/tree/master/terminal-emulator) library.

## ReCasaOS

[ReCasaOS](https://github.com/ReCasaOS/CasaOS) is a community continuation of CasaOS, maintained after IceWhale stopped releasing CasaOS in 2025. It keeps CasaOS's API, so Hearth uses the same calls for both. These notes come from its source, checked in November 2026 (release v0.4.95):

- **Same API.** Every call in the table above exists on ReCasaOS with the same request and reply. The app API adds a `409` reply when something else, such as a backup, is working on the app; Hearth shows its message.
- **Two-factor sign-in.** When it's on, a right password gets an HTTP 200 whose envelope says `10014` ("Two-factor code required") and carries a `pre_auth_token`. Hearth sends that token with the code to `POST /v1/users/2fa/verify` (`code` for the app's six digits, `recovery_code` for anything else), which answers like a normal login. A wrong code is `10015`. Any other `400` means the token ran out, and Hearth asks for the password again.
- **Accounts that aren't administrators.** ReCasaOS can have several accounts. One with the role "user" may only read a few things: the gateway answers anything else with `403` and `10011`. Most of Hearth won't work for such an account, and Hearth says to sign in with an administrator account.
- **HTTPS.** ReCasaOS also serves HTTPS on port 443, with a certificate it makes itself. Android doesn't trust that certificate, so sign in with the `http://` address (port 80 is still served) or give the server a certificate from a trusted authority. Hearth explains this when a certificate is refused.
- **Trash.** ReCasaOS moves deleted files to a trash with `DELETE /v1/batch?to_trash=true`, which answers `409` and `60007` with the paths it couldn't move (and why) while moving the rest. Hearth sends the flag only to ReCasaOS, told apart by `first_admin` in `GET /v1/users/status`, since CasaOS ignores it and deletes for good. The reply doesn't say where items went, so **Undo** finds them in `GET /v1/file/trash` (by path, newest first) and puts them back with `POST /v1/file/trash/restore`; an item whose name was taken meanwhile comes back as "name (restored)".
- **Tokens.** ReCasaOS accepts the raw token or `Bearer <token>`. Hearth keeps sending it raw, which both accept. Access tokens last 3 hours and are refreshed as on CasaOS.

## Security

- CasaOS has no TLS by default (and Android doesn't trust ReCasaOS's own certificate, see above), so Hearth allows plain HTTP (`network_security_config.xml`), and your password crosses the network unencrypted. Stay on your home network, or use Tailscale (built into Hearth), another VPN, or HTTPS for remote use. What goes over a tailnet is encrypted by Tailscale, with plain HTTP inside.
- Hearth's place on your tailnet is a set of keys made on the phone. They're saved in one file encrypted with AES-256, whose key is encrypted with the Android Keystore like the CasaOS tokens. The file stays out of backups, and signing out deletes it. Hearth only opens connections: it turns away any that other devices on the tailnet try to open to the phone (Tailscale's "shields up").
- Inside the phone, Hearth's connections to the tailnet go through a small proxy on `127.0.0.1`. Other apps could find its port, so it asks for a random password that's made up each time and never leaves Hearth's memory.
- Tailscale's library can send its log to Tailscale, and here that's compiled out. As with any Tailscale device, Tailscale's servers do see the device's name, phone model, Android version and addresses, and pass encrypted traffic along when there's no direct way.
- SSH is encrypted end to end. On the first connection, Hearth shows the server's host key fingerprint for you to confirm. It uses the same `SHA256:` format as `ssh-keygen -lf`. If the key changes later, Hearth warns you before connecting.
- A remembered SSH password and a saved SSH key (with its passphrase) are encrypted like the CasaOS tokens and wiped on sign-out. A key made on the phone never leaves it: only its public half can be copied. Signing out also closes any open shell.
- Programs on the server can't read or change the phone's clipboard. Text only moves when you copy or paste it.
- Pages in the in-app browser can't read the phone's files or other apps' content (`file:` and `content:` addresses are off).
- Logins saved by apps in the in-app browser stay in Hearth's private app storage. Hearth turns off Android backups, and copying its data to a new phone during setup, so none of its logins leave the phone.
- Only Android itself can list the servers Hearth puts in the Files app (the provider requires `MANAGE_DOCUMENTS`). Other apps only get the files or folders you pick for them, and links to a folder can't reach outside it (paths with `.` or `..` are refused). The provider is disabled while **Show in Android Files** is off and whenever the app lock is on.
- The home screen (`HomeActivity`) is disabled while **Use as home screen** is off, so Android can't start it or offer it as a home app. While it's on, it's the same app behind the same locks.
- The auth token is only sent to the server you signed in to, never to other hosts such as icon CDNs. A unit test covers this.

## Building

You need:

- The Android SDK and a JDK, version 21 or newer. Android Studio comes with both.
- The Android NDK, in the version that `app/build.gradle.kts` names. Gradle installs it by itself if you've accepted the SDK's licenses; otherwise get it in Android Studio's SDK Manager.
- [Go](https://go.dev/dl) 1.21 or newer, which fetches the version `tailnet/go.mod` asks for. If `go` isn't on your PATH, say where it is with the `hearth.go` Gradle property or the `HEARTH_GO` environment variable.

Go and the NDK are for Hearth's own Tailscale: the code in `tailnet/` is compiled into `libtailnet.so` for each kind of processor. The first build downloads Tailscale's source and takes a few minutes longer; after that it's only built again when that code changes.

From the command line, create `local.properties` pointing at your SDK. The file is per-machine and isn't committed.

```
# Windows
sdk.dir=C\:/Users/<you>/AppData/Local/Android/Sdk
# macOS / Linux
sdk.dir=/home/<you>/Android/Sdk
```

If `java` isn't on your PATH, point `JAVA_HOME` at Android Studio's bundled JDK, e.g. `C:\Program Files\Android\Android Studio\jbr` on Windows.

```
./gradlew :app:testDebugUnitTest    # unit tests
./gradlew :app:assembleDebug        # app/build/outputs/apk/debug/app-debug.apk
```

On Windows cmd or PowerShell, use `gradlew.bat` instead of `./gradlew`.

If the headless emulator crashes with the default software renderer, start it with `-gpu host`.

`./gradlew :app:assembleRelease` makes a shrunk release build. It's signed only if the `hearth.signing` Gradle property (for example in `~/.gradle/gradle.properties`) or the `HEARTH_SIGNING` environment variable points at a `keystore.properties` file with `storeFile`, `storePassword`, `keyAlias` and `keyPassword`. Otherwise the APK is left unsigned, which is how F-Droid builds it before signing it with its own key. The key and its properties file stay outside the repo.

The store listing (descriptions, changelogs, icon and screenshots) is in `fastlane/metadata/android/en-US/`. Each release adds `changelogs/<versionCode>.txt`. `docs/social-preview.png` is the picture GitHub shows when the repo is linked, set in the repo's Settings › General › Social preview.

### Trying out Tailscale without an account

`tailnet/testnet` is a pretend tailnet: a page to sign in on, a relay, and a device called `casaos` that passes its ports on to your computer. For example, with something that answers like CasaOS on port 8765:

```
cd tailnet
go run ./testnet -host 192.168.1.10 -forward 80=127.0.0.1:8765
```

The host is your computer's address as the phone or emulator sees it. Then point a debug build of Hearth there, and tap **Sign in with Tailscale**:

```
echo -n http://192.168.1.10:9123 | adb shell "run-as dev.hearth.casaos sh -c 'cat > files/tailnet-control-url'"
```

`go test ./...` in `tailnet/` tests the Go side against the same kind of pretend tailnet.

## Code layout

```
tailnet/   Hearth's own Tailscale device, in Go: tsnet behind a proxy on the phone, and a pretend tailnet to test with
app/src/main/kotlin/dev/hearth/casaos/
  data/    CasaClient (OkHttp + token refresh), Parsers (lenient JSON),
           AppSettings + ComposeYaml (app settings <-> compose YAML),
           ImageRegistry (an image's versions from Docker Hub / ghcr.io / other registries),
           SessionStore + SecretBox (saved servers, Keystore encryption), PrefsStore (settings),
           HomeWidgets (what Home shows, at what size, and each server's own arrangement),
           AppShortcuts (which apps the App shortcuts widget shows, and how they fit),
           WebLogins (the logins apps keep in the in-app browser),
           PhoneFiles (uploads from the phone, and copies for Open with and Share),
           Ssh + SshKeys + SshProfileStore (SSH sessions, keys and saved SSH logins),
           SavedSsh (runs commands with the saved SSH login), AppUsage (docker stats over SSH),
           Tailscale (the server's `tailscale status` over SSH, and the phone's VPN addresses),
           Tailnet (Hearth's own Tailscale: signing in and out, and which connections go through it),
           TailnetNative + AndroidTailnetPhone (its link to the Go code, and what that needs from the phone),
           TailnetSockets + WebTailnet (how OkHttp, SSH and the in-app browser use it),
           ServerFinder (finding servers on the Wi-Fi and the tailnet), FileSearch, FileSort, FileDownloader,
           WebDownload (files from apps opened in Hearth that the browser can't reach),
           Gallery + GalleryLoader (the gallery's photos, remembered or taken from the search index),
           PhotoThumbnails (a photo's preview from the start of a JPEG, and how much a thumbnail downloads),
           MeteredNetwork (whether the phone is on mobile data, looking under a VPN),
           AppLogs, AppLock, Alerts (what each background check should notify about),
           Transfers (runs one download or upload at a time for the whole app),
           SavedUploads (keeps what other apps save through Android Files until it's uploaded),
           Launcher (Hearth as the tablet's home screen, which HomeActivity is),
           SharedFiles (reads what other apps share with Hearth, and names the uploads)
  alerts/  the background check (WorkManager), its schedule and notifications
  files/   ServerDocumentsProvider: servers in Android's Files app (ServerDocuments holds its testable parts),
           PhotoThumbnails: draws thumbnails, and Coil's fetcher for them in Files and the gallery,
           SaveUploadWorker: has Android restart Hearth to finish uploading those saves (WorkManager),
           TransferService: keeps Hearth alive during a transfer and shows its notification
  share/   ShareActivity: "Hearth" in other apps' share menus, uploading to a folder you pick
  shortcuts/ LauncherShortcuts (Terminal, Files and Task manager on Hearth's icon),
           ServerTileService (the Quick Settings tile) and its TileRefreshWorker
  widget/  the home screen widget (Glance), its settings screen and saved readings
  report/  ServerReport (what a server report shows, read from CasaOS and over SSH, and its findings),
           ReportPdf (draws it as a PDF and saves it in Downloads/Hearth)
  ui/      theme, components, and one package per screen (screen + ViewModel together)
```

Unit tests are in `app/src/test/kotlin/dev/hearth/casaos/`. They cover the parsers, the API client (against a mock HTTP server), the SSH shell, keys, Task manager and Tailscale readings, server reports (against an in-process SSH server), text selection in the terminal, alerts, search, sorting, the app lock, Hearth's own Tailscale and more.
