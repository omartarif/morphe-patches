#!/bin/bash
# Builds dist/voice-alerts-<version>.mpp without Gradle. Needs java, dalvik-exchange (Ubuntu package), and:
#   KOTLINC      kotlinc 2.4 or newer          github.com/JetBrains/kotlin/releases
#   MORPHE_JAR   morphe-desktop-*-all.jar      github.com/MorpheApp/morphe-desktop/releases
#   ANDROID_JAR  an SDK platform's android.jar (only compiled against)
set -euo pipefail
cd "$(dirname "$0")"
VERSION=$(sed -n 's/^version=//p' version.properties)
rm -rf build && mkdir -p build/ext build/jar/META-INF build/jar/extensions dist

# The extension: plain Java 8 without lambdas, so dx can take it as it is.
javac -encoding UTF-8 -proc:none -nowarn -Xlint:-options -source 8 -target 8 -bootclasspath "$ANDROID_JAR" \
    -d build/ext $(find extension/src -name '*.java')
dalvik-exchange --dex --min-sdk-version=28 --output="$PWD/build/ext.dex" build/ext
mv build/ext.dex build/jar/extensions/voicealerts.mpe

# The patches: class files for the desktop patcher, the same as dex for the phone's.
"$KOTLINC" -no-stdlib -no-reflect -nowarn -jvm-target 1.8 -Xlambdas=class -Xsam-conversions=class \
    -Xstring-concat=inline -module-name voicealerts -cp "$MORPHE_JAR" -d build/patches $(find patches/src -name '*.kt')
dalvik-exchange --dex --min-sdk-version=28 --output="$PWD/build/jar/classes.dex" build/patches
cp -r build/patches/voicealerts build/jar/

cat > build/MANIFEST.MF <<END
Name: Voice alerts for bearinmind Maps
Description: Add-on to bearinmind's Google Maps patches: says cameras an
 d Waze alerts out loud, in English or Greek. Apply together with them.
Version: $VERSION
Timestamp: $(date +%s)000
Source: https://github.com/omartarif/morphe-patches
Author: omartarif
Website: https://github.com/omartarif/morphe-patches
License: GPLv3
Patcher-Version: 2.0.0
END
jar --create --file "dist/voice-alerts-$VERSION.mpp" --manifest build/MANIFEST.MF -C build/jar .
echo "dist/voice-alerts-$VERSION.mpp"
