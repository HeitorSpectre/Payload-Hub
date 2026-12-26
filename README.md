<div align="center">

<img src="docs/logo.svg" width="128" alt="Payload Hub logo">

# Payload Hub

A file manager, payload sender and media viewer for the jailbroken PS5, in one Android app.

[![Stars](https://img.shields.io/github/stars/HeitorSpectre/Payload-Hub?style=flat-square&color=3E7BFF)](https://github.com/HeitorSpectre/Payload-Hub/stargazers)
[![Release](https://img.shields.io/github/v/release/HeitorSpectre/Payload-Hub?style=flat-square&color=3E7BFF)](https://github.com/HeitorSpectre/Payload-Hub/releases/latest)
[![Downloads](https://img.shields.io/github/downloads/HeitorSpectre/Payload-Hub/total?style=flat-square&color=3E7BFF)](https://github.com/HeitorSpectre/Payload-Hub/releases)
![Android](https://img.shields.io/badge/Android-10%2B-3E7BFF?style=flat-square)
[![License](https://img.shields.io/badge/license-GPL--3.0-3E7BFF?style=flat-square)](LICENSE)

[**Download the APK**](https://github.com/HeitorSpectre/Payload-Hub/releases/latest)

</div>

## How to use

Keep the phone and the PS5 on the same Wi-Fi.

<table>
<tr>
<td align="center" width="33%"><img src="docs/console.png" alt="Adding a console"><br><b>1. Add your PS5</b><br>Search the Wi-Fi or type the IP address.</td>
<td align="center" width="33%"><img src="docs/payloads.png" alt="Payloads tab"><br><b>2. Send payloads</b><br>Pick an .elf or .bin and tap Send.</td>
<td align="center" width="33%"><img src="docs/manager.png" alt="Payload Manager screen"><br><b>3. Payload Manager</b><br>Drag to reorder, change delays, install and update.</td>
</tr>
<tr>
<td align="center"><img src="docs/games.png" alt="Games tab"><br><b>4. Games</b><br>See every installed game. Tap one to look for updates, save a copy of the update or delete updates and DLC.</td>
<td align="center"><img src="docs/media.png" alt="Media tab"><br><b>5. Screenshots and videos</b><br>Tap a game to see its captures.</td>
<td align="center"><img src="docs/files.png" alt="Files tab"><br><b>6. Files</b><br>Hold a file to copy, move, rename or delete it. Tap + to send files, install a PKG or have the PS5 extract and install compressed games (installing needs nexHEN, etaHEN, OnionHEN, HyperHEN or PKG Manager on the PS5).</td>
</tr>
<tr>
<td align="center" colspan="3"><img width="33%" src="docs/queue.png" alt="Queue tab"><br><b>7. Queue</b><br>Transfers carry on in the background.</td>
</tr>
</table>

## Build

```
./gradlew assembleRelease
```

## License

[GPL-3.0](LICENSE). JPEG XR photos are decoded with [jxrlib](native/jxrlib/LICENSE) (BSD 2-Clause). The [console helper](console) that extracts files uses [7-Zip](https://github.com/ip7z/7zip) (LGPL, with the unRAR restriction).
