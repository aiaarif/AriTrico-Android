# AriTrico Android APK — Termux ও GitHub দিয়ে বিল্ড গাইড

## ১. আনজিপ করা
ফোনের `Download` ফোল্ডারে `AriTrico-Android-v12.0.1.zip` রেখে Termux-এ চালান:

```bash
termux-setup-storage
pkg update && pkg install -y git unzip
cd ~
rm -rf AriTrico-Android
unzip ~/storage/downloads/AriTrico-Android-v12.0.1.zip -d ~
cd ~/AriTrico-Android
ls -la
```

## ২. GitHub-এ নতুন রিপোজিটরি তৈরি ও পুশ
1. GitHub-এ নতুন একটি রিপোজিটরি তৈরি করুন (নাম: `aritrico-android`, Public বা Private যেকোনোটি)।
2. Termux-এ নিচের কমান্ডগুলো চালান (`YOUR_USERNAME` ও `YOUR_TOKEN` নিজেরটা বসান):

```bash
git init -b main
git config user.name "Md Ariful Islam Arif"
git config user.email "ariftecnico@gmail.com"
git add .
git commit -m "Initial AriTrico Android v12.0.1 project"
git remote add origin https://github.com/YOUR_USERNAME/aritrico-android.git
git push -u origin main
```

## ৩. GitHub থেকে APK ডাউনলোড
1. রিপোজিটরির **Settings → Actions → General → Workflow permissions**-এ গিয়ে **Read and write permissions** চালু করলে সরাসরি **Releases** থেকে `.apk` ফাইল নামানো যাবে (আনজিপ লাগবে না)।
2. **Actions** ট্যাবে গিয়ে `Build AriTrico Android APK` বিল্ডটি সবুজ (✓) হওয়া পর্যন্ত ৩–৫ মিনিট অপেক্ষা করুন।
3. **Releases** (সরাসরি `.apk`) অথবা বিল্ডের নিচে **Artifacts → AriTrico-v12.0.1-APK** ডাউনলোড করে `AriTrico-v12.0.1.apk` ইনস্টল ও শেয়ার করুন!

## ৪. ভবিষ্যতে Netlify আপডেট দিলে কী হবে?
যেকোনো নতুন ফিচার বা ফিক্স Netlify-এ (`arifelettrico.netlify.app`) ডিপ্লয় করলে (বিশেষ করে `sw.js`-এর `CACHE_NAME` বা `index.html` বদলালে) ইনস্টল করা Android অ্যাপটি ইন্টারনেট পেলেই ব্যাকগ্রাউন্ডে নতুন ফাইল নামিয়ে নিচে **New Update Available → Update Now** ব্যানার দেখাবে! বারবার APK বানিয়ে শেয়ার করতে হবে না।


## Protected Offline APK Build

- Keep editing the original web app at `app/src/main/assets/www/index.html`.
- Android Gradle runs `prepareProtectedAssets` before `preBuild`; it copies the complete assets tree to `app/build/generated/protectedAssets/` and packs only the generated `www/index.html`.
- The original source file is never overwritten.
- Python 3 (`python3`) must be installed for local builds. GitHub Actions Ubuntu runners already include Python 3.
- The APK native WebView handler unpacks and validates the bundled HTML before serving it, so the WebView does not need `DecompressionStream` for the packaged copy.
