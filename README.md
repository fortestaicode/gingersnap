<h1 align="center">
  <img src="docs/images/gingersnap.png" width="110" alt="Gingersnap icon"><br>
  Gingersnap
</h1>

<p align="center">
  An HTTP and HTTPS debugging proxy for Android with a built-in browser.<br>
  Inspect, edit and replay requests on your device.
</p>

<p align="center">
  <a href="#inspect-your-first-request">Getting started</a> ·
  <a href="#built-in-browser">Browser</a> ·
  <a href="#tools">Tools</a> ·
  <a href="#build">Build</a> ·
  <a href="PRIVACY.md">Privacy</a> ·
  <a href="SECURITY.md">Security</a>
</p>

<p align="center">
  <a href="docs/images/browser.png"><img src="docs/images/browser.png" width="31%" alt="Browser showing the Orbit demo site"></a>
  <a href="docs/images/history.png"><img src="docs/images/history.png" width="31%" alt="History showing requests from the Orbit demo"></a>
  <a href="docs/images/repeater.png"><img src="docs/images/repeater.png" width="31%" alt="Repeater showing a formatted JSON request"></a>
</p>

## Inspect your first request

Requires Android 8.0+ and WebView proxy support for traffic capture. No root, VPN or desktop required.

1. Create or open a project. The proxy starts on `127.0.0.1:8080` by default.
2. For HTTPS, go to Settings → HTTPS certificates → Export CA certificate. Install the file as a CA certificate in Android settings.
3. Visit a site in Browser, then open Tools → History and tap a request.

## Built-in browser

Use Console to run JavaScript with autocomplete and search logs, warnings and errors. Open Storage to inspect and edit cookies, local storage and session storage. Cookie editing and switching between frame contexts depend on WebView support.

## Tools

| Tool | What it does |
| --- | --- |
| History | Search traffic and compare original and edited messages. |
| Intercept | Pause and edit traffic before forwarding it. |
| Repeater | Edit and resend a request or review previous sends. |
| Intruder | Compare responses across request variations. |
| Sitemap | Browse captured traffic by host and path. |
| Rules | Set project scope and automatic replacements. |
| Notes | Write and preview Markdown notes. |

Hold Tools, slide to a tool and release to open it.

## Build

Use JDK 17 or 21 and Android SDK Platform 36. Set `ANDROID_HOME` or specify `sdk.dir` in `local.properties`.

```sh
./gradlew :app:assembleDebug
```

The APK is at `app/build/outputs/apk/debug/app-debug.apk`.

Use JDK 21 for the formatting check.

```sh
./gradlew checkJavaFormat :app:testDebugUnitTest :app:lintDebug
```

## Contributing

Contributions, bug reports and suggestions are welcome. For significant changes, please open an issue first. [Report vulnerabilities privately](SECURITY.md).

## License

[GPL-3.0-only](LICENSE) · [Third-party notices](docs/third-party.md)
