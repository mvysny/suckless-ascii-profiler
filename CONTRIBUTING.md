# Contributing

Thank you so much for making the profiler better.
Please feel free to open bug reports to discuss new features; PRs are welcome as well :)

# Releasing

To release the library to Maven Central:

1. Edit `build.gradle.kts` and remove `-SNAPSHOT` in the `version =` stanza, e.g. "0.6"
2. Bump the version in the Gradle and Maven snippets of the README's "Usage" section to match the release, and
   update the note below them
3. Run `./gradlew clean build publish closeAndReleaseStagingRepositories`. It needs `sonatypeUsername` /
   `sonatypePassword` and the `signing.*` keys in `~/.gradle/gradle.properties`.
4. (Optional) watch [Maven Central Publishing Deployments](https://central.sonatype.com/publishing/deployments) as the deployment is published.
5. Commit with the commit message of simply being the version being released, e.g. "0.6"
6. git tag the commit with the same tag name as the commit message above, e.g. `0.6`
7. `git push`, `git push --tags`
8. Add the `-SNAPSHOT` back to the `version =` while increasing the version to something which will be released in the future,
   e.g. 0.7-SNAPSHOT, then commit with the commit message "0.7-SNAPSHOT" and push.
