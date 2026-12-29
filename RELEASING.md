# Releasing pgrace

Only the standalone `io.github.mostavassoli:pgrace` library ships. The root
POM and both examples are not published. **Maven Central releases are permanent:
you cannot delete them or change them in place.** Do not deploy from a snapshot
or without the owner's approval.

## Set up the release workstation (owner only)

1. Sign in to the [Central Portal](https://central.sonatype.com/) with GitHub.
   Confirm that `io.github.mostavassoli` is verified under **Namespaces**.
2. [Generate a Portal user token](https://central.sonatype.org/publish/generate-portal-token/).
   Add this server to `~/.m2/settings.xml` on the release workstation, merging
   it with any existing settings. Keep the token out of Git and logs.

   ```xml
   <settings>
     <servers>
       <server>
         <id>central</id>
         <username>TOKEN_USERNAME</username>
         <password>TOKEN_PASSWORD</password>
       </server>
     </servers>
   </settings>
   ```

3. Install [Gpg4win](https://www.gpg4win.org/) on Windows and check
   `gpg --version`. Run `gpg --gen-key` using **Mostafa Tavassoli** and
   `68356134+mosTavassoli@users.noreply.github.com`. Protect the key with a
   passphrase. Find the fingerprint and upload only the public key:

   ```sh
   gpg --list-secret-keys --with-fingerprint
   gpg --keyserver hkps://keyserver.ubuntu.com --send-keys FINGERPRINT
   gpg --keyserver hkps://keys.openpgp.org --send-keys FINGERPRINT
   ```

   Replace `FINGERPRINT` with the full fingerprint. Use that key as GPG's
   default signing key. Supply the passphrase through `MAVEN_GPG_PASSPHRASE`
   for the release process only, not on the Maven command line or in a file.

## Release after approval

In the steps below, replace `X.Y.Z` with the version being released.

1. Use Java 21, Maven 3.9.x, and a running Docker engine. Set the project
   version to `X.Y.Z` in `pom.xml`, `pgrace/pom.xml`, and
   `pgrace-spring-example/pom.xml`. Update the `pgrace-parent` version in
   `pgrace-example/pom.xml` to match. Do not change the Spring Boot parent
   version. Add the release notes to `CHANGELOG.md`. Run
   `mvn verify`, commit the release version, and merge it. Release from that
   merged commit with a clean working tree. Check on GitHub that the pull request is merged, pull, and check that
   `pgrace/pom.xml` has no `-SNAPSHOT`; otherwise the upload fails with 403.
2. From the repository root, release only the library (this keeps the root and
   both examples out of the release build entirely):

   ```sh
   mvn -f pgrace/pom.xml -Prelease clean deploy
   ```

   Do not add `-Dgpg.skip`. Maven signs the POM and all three JARs.

   On Windows, unlock the key in the same session first, then run the deploy
   within a few minutes: `"test" | gpg --clearsign` opens the GPG passphrase
   window, and gpg-agent caches the passphrase for about 10 minutes. Check it
   with `"test" | gpg --batch --pinentry-mode error --clearsign`, which must
   print a signature without opening a window. If a deploy still hangs at
   signing, stop Maven and also end the leftover `gpg.exe` process. It keeps a
   file in `pgrace/target` locked, and the next `clean` fails. (For 0.1.0, passing the
   passphrase through `MAVEN_GPG_PASSPHRASE` left gpg waiting at "signing";
   unlocking the key first worked.) The Central plugin generates the
   checksums, uploads the bundle, and waits for validation. It does not publish.
3. Open [Deployments](https://central.sonatype.com/publishing/deployments).
   Check that the validated deployment contains only
   `io.github.mostavassoli:pgrace:X.Y.Z`, then click **Publish**. Wait until it
   shows **Published**.
4. Tag the release commit with `git tag -a vX.Y.Z -m "Release X.Y.Z"` and push
   it: `git push origin vX.Y.Z`. Update the README install section to use
   version `X.Y.Z` from Maven Central (no clone, no `mavenLocal()`).
5. Set the same four versions to the next `-SNAPSHOT` version and commit the change.

`keyserver.ubuntu.com` is enough for Central. `keys.openpgp.org` may not list a
key whose only email is a GitHub noreply address, because it cannot verify it.

For local preparation without credentials or GPG, run
`mvn -Prelease "-Dgpg.skip" verify`. This builds the library, sources, and
Javadoc JARs without signing or uploading anything.
