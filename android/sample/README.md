# Bareed sample

Build the sample with `./gradlew --offline :sample:assembleDebug`.

The endpoint is read from the Gradle property `bareedEndpoint`, defaulting to `http://127.0.0.1:8787/report`.

If `BareedConfig.themeResId` is not zero, `ReportActivity` calls `setTheme` with that theme before creating the window. The app theme must then provide the same translucent window attributes as `Theme.Bareed.Popup`: `android:windowIsTranslucent` true, a transparent `android:windowBackground`, and `android:backgroundDimEnabled` false. The activity window itself stays invisible behind the consent dialog.
