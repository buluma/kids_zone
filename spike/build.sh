#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")"
sdk=${ANDROID_HOME:-"$HOME/Library/Android/sdk"}
export PATH="$sdk/build-tools/37.0.0:$PATH"
android="$sdk/platforms/android-37.0/android.jar"
umask 077
mkdir -p out
if [[ ! -f out/spike.p12 ]]; then
  openssl rand -hex 24 > out/spike.pass
  keytool -genkeypair -keystore out/spike.p12 -storepass:file out/spike.pass -alias spike \
    -keyalg RSA -keysize 2048 -validity 90 -dname "CN=Disposable Kids Zone test"
fi
for app in target probe; do
  dir=$(mktemp -d "out/$app.XXXXXX")
  mkdir "$dir/classes"
  resources=()
  if [[ -d $app/res ]]; then
    aapt2 compile --dir "$app/res" -o "$dir/resources.zip"
    resources+=("$dir/resources.zip")
  fi
  aapt2 link -I "$android" --manifest "$app/AndroidManifest.xml" \
    --min-sdk-version 30 --target-sdk-version 37 -o "$dir/base.apk" ${resources[@]+"${resources[@]}"}
  javac --release 11 -classpath "$android" -d "$dir/classes" "$app"/*.java
  jar cf "$dir/code.jar" -C "$dir/classes" .
  d8 --min-api 30 --lib "$android" --output "$dir" "$dir/code.jar"
  (cd "$dir" && zip -q base.apk classes.dex)
  zipalign -f 4 "$dir/base.apk" "$dir/aligned.apk"
  apksigner sign --ks out/spike.p12 --ks-pass file:out/spike.pass --out "out/$app.apk" "$dir/aligned.apk"
  apksigner verify "out/$app.apk"
done
