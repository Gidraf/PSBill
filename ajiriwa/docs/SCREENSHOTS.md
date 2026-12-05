# Pictures of every screen (no emulator)

The real Compose screens are drawn on the JVM (Robolectric native graphics + Roborazzi) from made-up sample data
(shop "Maji Safi", customers like "Mary Achieng"; no real data). Every API call is answered by
`src/test/java/com/example/psbill/screenshots/Fixtures.kt` through `ActivityLog.testClient` (never set in the app).

```bash
./gradlew :ajiriwa:testDebugUnitTest -Pscreens --tests '*screenshots*'
```

Output (git-ignored): `ajiriwa/screenshots/<phone|full>/<light|dark>/NN-name.png`
- `phone` = what fits on a 411 x 891 dp phone, `full` = the whole page on one tall picture.
- Without `-Pscreens` these tests are skipped, so the normal unit tests stay fast.

Add a screen: sample answers in `Fixtures.kt` (longest matching path prefix wins), then a test in
`OwnerScreensShots.kt` / `ModuleScreensShots.kt` (`shoot(name) { Screen(ctx()) }`, or `shots { snap(); tap("Tab"); snap() }`).

Behind a TLS-inspecting proxy, Gradle and Robolectric need a trust store with the Mac's keychain CAs:
`-Dorg.gradle.jvmargs="-Xmx4g -Djavax.net.ssl.trustStore=<ts.jks> -Djavax.net.ssl.trustStorePassword=changeit"`
(the test task passes the same trust store on to the test JVM).

Not drawn: map tiles (no network: the map is grey, pins and the path still show), photos, the sign-in screen and the
app shell (drawer / bottom bar live inside MainActivity).
