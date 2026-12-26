# Console helper

A small program that Payload Hub sends to the PS5. It extracts compressed files, installs the packages inside in the right order and cleans up, even with the app closed.

- `src/`: the program. It speaks JSON over HTTP on port 8796.
- `build.sh`: builds it for the console, or for Linux to test it on a PC. It needs the source of [7-Zip](https://github.com/ip7z/7zip) and the [PS5 payload SDK](https://github.com/ps5-payload-dev/sdk).
- `test/`: runs the Linux version with real compressed files and a pretend installer.

7-Zip is under the GNU LGPL. Its RAR code comes from unRAR and may not be used to develop a RAR (WinRAR) compatible archiver.
