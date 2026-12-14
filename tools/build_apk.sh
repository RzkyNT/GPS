#!/bin/bash
# Build APK GPS Changer v2.3 tanpa Gradle (pipeline terbukti dari v2.1):
# aapt2 (res app + res osmdroid) -> ecj (app + R duplikat org.osmdroid.library) ->
# d8 (merge dex app + osmdroid) -> zip -> zipalign -> apksigner
set -e

BASE=/home/z/my-project
SDK=$BASE/android-sdk
BT=$SDK/build-tools-34
PLAT=$SDK/platforms/android-34/android.jar
OSM=$BASE/osmdroid-extract
PROJ=$BASE/work/GPSChanger
SRC=$PROJ/app/src/main
OUT=$BASE/work/out
APK_NAME=GPS-Changer-v2.3.apk
DL=$BASE/download

export JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64
JDK=$JAVA_HOME/bin
ECJ=$BASE/ecj.jar

echo "== [1/9] Bersihkan output =="
rm -rf $OUT
mkdir -p $OUT/classes $OUT/classes-dup $OUT/gen $OUT/gen-dup $OUT/dex

echo "== [2/9] aapt2 compile resources (app + osmdroid) =="
$BT/aapt2 compile --dir $SRC/res -o $OUT/res-app.zip
$BT/aapt2 compile --dir $OSM/res -o $OUT/res-osm.zip

echo "== [3/9] aapt2 link manifest + resources =="
$BT/aapt2 link \
  -o $OUT/base-unsigned.apk \
  -I $PLAT \
  --manifest $SRC/AndroidManifest.xml \
  --java $OUT/gen \
  --min-sdk-version 26 \
  --target-sdk-version 34 \
  --version-code 5 \
  --version-name 2.3.0 \
  --auto-add-overlay \
  $OUT/res-app.zip \
  $OUT/res-osm.zip

echo "== [4/9] Duplikasi R untuk paket org.osmdroid.library =="
mkdir -p $OUT/gen-dup/org/osmdroid/library
sed 's/^package com\.zai\.gpschanger;/package org.osmdroid.library;/' \
    $OUT/gen/com/zai/gpschanger/R.java > $OUT/gen-dup/org/osmdroid/library/R.java
$JDK/java -jar $ECJ -nowarn -source 1.8 -target 1.8 \
    -classpath $PLAT \
    -d $OUT/classes-dup \
    $OUT/gen-dup/org/osmdroid/library/R.java 2>&1 | grep -viE "bootstrap|warning" || true

echo "== [5/9] Compile app (ECJ) =="
find $SRC/java -name '*.java' > $OUT/sources.txt
$JDK/java -jar $ECJ -nowarn -source 1.8 -target 1.8 \
  -classpath $PLAT:$OSM/classes.jar \
  -d $OUT/classes \
  @$OUT/sources.txt 2>&1 | grep -viE "bootstrap class path" || true
NCLASS=$(find $OUT/classes -name '*.class' | wc -l)
echo "classes app: $NCLASS"
if [ "$NCLASS" -lt 10 ]; then echo "GAGAL: terlalu sedikit class"; exit 1; fi

echo "== [6/9] d8 dex (app + dup-R + osmdroid classes.jar) =="
cd $OUT/classes && rm -f $OUT/app.jar && zip -q -r $OUT/app.jar .
cd $OUT/classes-dup && zip -q $OUT/app.jar $(find . -name '*.class' -printf '%P\n')
$JDK/java -cp $BASE/r8.jar com.android.tools.r8.D8 --release --min-api 26 --lib $PLAT \
  --output $OUT/dex $OUT/app.jar $OSM/classes.jar

echo "== [7/9] Pack classes.dex into APK =="
cd $OUT/dex && zip -q -j $OUT/base-unsigned.apk classes.dex

echo "== [8/9] zipalign + sign (keystore sama dengan versi sebelumnya, tanpa reinstall) =="
$BT/zipalign -f 4 $OUT/base-unsigned.apk $OUT/aligned.apk

KS=$BASE/android-build/debug.keystore
$BT/apksigner sign \
  --ks $KS \
  --ks-pass pass:gpschanger123 --key-pass pass:gpschanger123 \
  --out $OUT/$APK_NAME \
  $OUT/aligned.apk

echo "== Verifikasi =="
$BT/apksigner verify --print-certs $OUT/$APK_NAME | head -4
$BT/aapt2 dump badging $OUT/$APK_NAME | head -6
$BT/dexdump $OUT/dex/classes.dex 2>/dev/null | grep -c "Class descriptor" || true

cp $OUT/$APK_NAME $DL/$APK_NAME
echo "APK tersalin ke $DL/$APK_NAME"
ls -la $DL/$APK_NAME
