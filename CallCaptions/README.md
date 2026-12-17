# Call Captions (test version)

Chinese speech -> English captions in a floating box over any app.
Uses Google speech recognition (zh-CN) + ML Kit offline translation. Free, no minute limit.

## Get the APK without a PC (GitHub, free)
1. Create a GitHub account and a new repository.
2. Upload all files in this folder (keep the folder structure, including .github/workflows).
3. Open the Actions tab -> "Build APK" -> wait ~5 min -> download "CallCaptions-apk" (zip with the .apk inside).

## Or build on a PC
Open this folder in Android Studio -> Build -> Build APK(s). APK: app/build/outputs/apk/debug/app-debug.apk

## Test
1. Install the APK, open it, tap Start captions and allow microphone, notifications, "Display over other apps".
2. On OPPO: Settings -> Apps -> Call Captions -> Battery -> Allow background activity.
3. Start a WeChat/WhatsApp video call on LOUDSPEAKER.
4. Watch "mic NN" in the box. If it jumps when the other person talks, the phone lets us hear the call. If it stays flat or shows "AUDIO" errors, the mic is blocked during calls.
