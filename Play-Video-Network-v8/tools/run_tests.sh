#!/bin/bash
# Runs every unit test of the app's pure-Java logic on a desktop JDK 11+ (no Android needed).
# Usage: bash tools/run_tests.sh      (from the project root, needs: java, keytool)
set -e
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SRC="$ROOT/MediaHub/app/src/main/java/com/example/mediahub"
W="$(mktemp -d)"; mkdir -p "$W/com/example/mediahub" "$W/android/content/res" "$W/out"
cp "$SRC"/{M3uPlaylistParser,TrustBundle,SettingsModel,UpdateChecker,Net,MountParser}.java "$W/com/example/mediahub/"
mkdir -p "$W/android/app" "$W/android/os"
cp "$ROOT"/tools/*Test.java "$W/com/example/mediahub/"
# minimal stand-ins for the two Android classes that Net.java mentions
cat > "$W/android/content/res/AssetManager.java" <<'J'
package android.content.res;
public final class AssetManager { public java.io.InputStream open(String n) throws java.io.IOException { return null; } }
J
# CrashLog (the stack-trace text) needs a few more stand-ins
cp "$SRC"/CrashLog.java "$W/com/example/mediahub/"
cat > "$W/com/example/mediahub/R.java" <<'J'
package com.example.mediahub;
public final class R { public static final class string { public static final int crash_title=1, ok=2; } }
J
cat > "$W/com/example/mediahub/UpdateHelper.java" <<'J'
package com.example.mediahub;
final class UpdateHelper { static String currentVersion(android.content.Context c){ return "test"; } }
J
cat > "$W/android/app/Activity.java" <<'J'
package android.app;
public class Activity extends android.content.Context { }
J
cat > "$W/android/app/AlertDialog.java" <<'J'
package android.app;
public class AlertDialog { public static class Builder { public Builder(android.content.Context c){} public Builder setTitle(int r){return this;} public Builder setMessage(CharSequence m){return this;} public Builder setPositiveButton(int r, android.content.DialogInterface.OnClickListener l){return this;} public AlertDialog show(){return null;} } }
J
cat > "$W/android/content/DialogInterface.java" <<'J'
package android.content;
public interface DialogInterface { interface OnClickListener { void onClick(DialogInterface d, int w); } }
J
cat > "$W/android/os/Build.java" <<'J'
package android.os;
public class Build { public static final String MODEL="m"; public static class VERSION { public static final String RELEASE="4.3"; } }
J
cat > "$W/android/os/Environment.java" <<'J'
package android.os;
public class Environment { public static java.io.File getExternalStorageDirectory(){ return new java.io.File("/tmp"); } }
J
cat > "$W/android/content/Context.java" <<'J'
package android.content;
public abstract class Context { public android.content.res.AssetManager getAssets(){return null;} public java.io.File getFilesDir(){return new java.io.File("/tmp");} public Context getApplicationContext(){return this;} }
J
cd "$W"
# test certificates: a self-signed server, and a private CA that signs a server certificate
P="-storetype PKCS12 -storepass changeit -keypass changeit"
keytool -genkeypair -alias s -keyalg RSA -keysize 2048 -validity 2 -dname "CN=localhost" -ext san=dns:localhost -keystore ks.p12 $P 2>/dev/null
keytool -genkeypair -alias ca  -keyalg RSA -keysize 2048 -validity 3 -dname "CN=Test Root CA" -ext bc:c -keystore ca.p12 $P 2>/dev/null
keytool -genkeypair -alias srv -keyalg RSA -keysize 2048 -validity 3 -dname "CN=localhost" -keystore srv.p12 $P 2>/dev/null
keytool -certreq -alias srv -keystore srv.p12 -file srv.csr $P 2>/dev/null
keytool -gencert -alias ca -keystore ca.p12 -infile srv.csr -outfile srv.crt -ext san=dns:localhost -validity 3 -rfc $P 2>/dev/null
keytool -exportcert -alias ca -keystore ca.p12 -rfc -file ca.pem $P 2>/dev/null
keytool -importcert -alias ca -file ca.pem -keystore srv.p12 -noprompt $P 2>/dev/null
keytool -importcert -alias srv -file srv.crt -keystore srv.p12 $P 2>/dev/null
cp "$ROOT/MediaHub/app/src/main/assets/cacerts.pem" real.pem
javac -nowarn -d out $(find . -name '*.java') 2>&1 | grep -v '^Note' || true
for t in M3uParserTest SettingsModelTest TlsLenientTest TrustBundleTest UpdateCheckerTest CrashLogTest MountParserTest PlaybackFlowTest; do
  echo "=== $t"; java -cp out com.example.mediahub.$t 2>&1 | grep -v JAVA_TOOL | grep -E "FAIL|PASSED|FAILED" || true
done
rm -rf "$W"
