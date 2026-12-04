#!/bin/sh
# Generates the personal signing key used by the release build (personal use only).
cd "$(dirname "$0")/.." && mkdir -p keystore
keytool -genkeypair -v -keystore keystore/forgotten.jks -storepass forgotten -keypass forgotten \
  -alias forgotten -keyalg RSA -keysize 2048 -validity 36500 -dname "CN=Forgotten, O=Personal"
