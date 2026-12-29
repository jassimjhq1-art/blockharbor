# Block Harbor for Android

تطبيق أندرويد يشغّل سيرفر Minecraft Java محليًا على الهاتف. يدعم Vanilla وPaper وFabric مع فهرس Mojang وملفات Modrinth المتوافقة. خيارات Bedrock وForge وNeoForge وQuilt تحفظ الإعداد فقط في هذا الإصدار.

## التشغيل على الهاتف

1. أنشئ سيرفر Java، واختر الإصدار والرام واللاعبين والإضافات.
2. اضغط «إنشاء وتشغيل السيرفر». ينزّل التطبيق Java وملفات السيرفر أول مرة ويتحقق من الملفات من داخل التطبيق. زر التشغيل يتضمن الموافقة على اتفاقية Minecraft المرتبطة في الواجهة.
3. عنوان الاتصال يظهر في بطاقة السيرفر عند الجاهزية. يقدر لاعب Minecraft Java يدخل من نفس شبكة Wi-Fi.
4. زر «إيقاف» يرسل أمر حفظ العالم وإيقافه. سجلات التشغيل والعوالم تُحفظ في بيانات التطبيق.

تقدر تختار JAR مخصص من شاشة الإصدار. التطبيق يستخدم صلاحية الملف من منتقي أندرويد ويحتفظ بنسخة في بيانات السيرفر. على بعض الأجهزة، إيقاف التطبيق بالقوة يوقف السيرفر أيضًا.

## البناء

المتطلبات هي Android SDK Platform 35 وBuild Tools 35.0.0، وJDK و`zip`. يمكن استخدام مترجم ECJ عند تعيين `ECJ_JAR`.

```bash
export ANDROID_JAR="$ANDROID_SDK_ROOT/platforms/android-35/android.jar"
export ANDROID_BUILD_TOOLS="$ANDROID_SDK_ROOT/build-tools/35.0.0"
export XZ_JAR="/path/to/xz-1.10.jar"
export BLOCKHARBOR_KEYSTORE="/private/blockharbor.p12"
read -rs BLOCKHARBOR_STORE_PASSWORD
export BLOCKHARBOR_STORE_PASSWORD
export NDK_TOOLCHAIN="/path/to/android-ndk/toolchains/llvm/prebuilt/linux-x86_64"
./build-native.sh
./build.sh
unset BLOCKHARBOR_STORE_PASSWORD
```

## إصدار تحديث

1. ارفع `android:versionCode` في `AndroidManifest.xml` وعدّل `android:versionName`.
2. ابنِ APK بنفس مفتاح الإصدار الأول. خزّن المفتاح وكلمة المرور في مكان خاص. ملف APK العام مخصص للتوزيع.
3. ارفع APK إلى استضافة HTTPS، وأنشئ ملف التحديث من رابط APK على الاستضافة.

```bash
python3 make-update.py BlockHarbor.apk "$BLOCKHARBOR_APK_URL" \
  --build-tools "$ANDROID_BUILD_TOOLS" --notes "ملاحظات الإصدار"
```

4. ارفع `update.json` إلى استضافة HTTPS وضع رابطه في «التحديثات ← رابط التحديثات» داخل التطبيق. التطبيق يفحص الرابط عند التشغيل ويعرض التحديث عندما يكون رقم الإصدار أعلى. خيار «اختيار ملف APK» يتيح تحديث التطبيق من ملف محلي.
5. Android يعرض تأكيد التثبيت. يتحقق التطبيق من اسم الحزمة ورقم إصدار أحدث وتوقيع الإصدار المثبّت. تحديثات الرابط يُتحقّق من SHA-256 لها أيضًا.
