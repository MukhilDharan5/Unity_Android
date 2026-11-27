# scrcpy Android 17 desktop backport

The phone asset `app/src/main/assets/scrcpy/server.jar` is scrcpy 5.0.1 with
[upstream PR #7055](https://github.com/Genymobile/scrcpy/pull/7055), commit
`ce241c2`, backported without additional server changes. The patch retains its
upstream Apache-2.0 license; the full license accompanies the asset.

On API 37+, decorated virtual displays use `ALLOWS_CONTENT_MODE_SWITCH` instead
of the incompatible `OWN_CONTENT_ONLY` / `SHOULD_SHOW_SYSTEM_DECORATIONS` flags.
This lets Android's desktop shell provide native window controls. Older Android
versions and single-app virtual displays retain upstream behavior. The protocol
and version stay 5.0.1, compatible with the unmodified Linux client.

Rebuild from Unity_Android with `python3 scripts/setup-scrcpy-server.py`.
The script verifies the source archive and patch before running upstream's
`server/build_without_gradle.sh`, then verifies the output. Toolchain: JDK 21,
Android platform `37.0`, build tools `37.0.0`. Two clean builds produced the same
SHA-256. The SDK and JDK default to `.tools/android-sdk` and `.tools/jdk21`.

- Source: `https://codeload.github.com/Genymobile/scrcpy/tar.gz/refs/tags/v5.0.1`
- Source SHA-256: `a24b996ac23d0f674d3237c00b39a97829d8acbe9e1657a6c216fd51ea488ee5`
- Patch SHA-256: `f4764ddfaf0a1f4496c6587c99cd9121444c3f5a9dbb6bfd848d502c14e21665`
- Server SHA-256: `bd5bddb41d7519374d63530e23a7bf428edd76fd7a0ac9bc4670524babcc181e`

Unity also sets windowing mode 5 on the exact session's virtual display before
opening its launcher. Neither operation changes phone-wide freeform settings.
