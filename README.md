# Plist Support

Native support for Apple property list (`.plist`) files in any JetBrains IDE. Nothing else: no Swift toolchain, no mini-IDE, no Xcode.

<!-- Plugin description -->
Edit Apple property list files directly in your JetBrains IDE, without opening Xcode.

<ul>
  <li><b>XML plists</b>: <code>.plist</code>, <code>.entitlements</code> and <code>.xcprivacy</code> files get syntax highlighting, formatting and validation against the property list DTD (works offline).</li>
  <li><b>Binary plists</b>: <code>bplist00</code> files open as readable XML and are saved back as binary automatically.</li>
  <li><b>Table editor</b>: an Xcode-style Key / Type / Value tree next to the text editor.</li>
  <li><b>Known Apple keys</b>: completion, quick documentation and type checks for Info.plist, entitlements and privacy manifest keys.</li>
</ul>
Lightweight: it depends only on the platform and XML modules, so it works in IntelliJ IDEA, Android Studio, WebStorm, PyCharm, Rider, GoLand and the rest.
<!-- Plugin description end -->

## Compatibility

IDE version 2024.3 and newer (build 243+), any IntelliJ-based product.

## Build

```
./gradlew buildPlugin   # zip in build/distributions
./gradlew runIde        # sandbox IDE
./gradlew test
./gradlew verifyPlugin
```

Requires JDK 21.

## License

[MIT](LICENSE)
