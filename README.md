# PhishGuard — on-device SMS & Gmail phishing detector (Android)

PhishGuard scans every incoming SMS and every new Gmail message **on the phone** with the
improved CSE475 phishing model, and **notifies you only when a message is a threat**.
Safe messages never produce a notification.

```
PhishGuard/
├── ml/                     Python: experiments, final training, export to the phone
│   ├── textnorm.py         text normalisation (mirrored in TextNormalizer.kt)
│   ├── experiments.py      feature/model comparison (random + temporal split)
│   ├── combine.py          SVM + Naive Bayes combination rules
│   ├── inspect_temporal.py why the original model failed on the temporal split
│   ├── bangla_experiments.py  SMS model comparison on the Bangladeshi SMS set
│   ├── tune_sms.py         picks SMS model settings on the Bangla validation split
│   ├── train_export.py     trains final models, writes .pgm model files + parity tests
│   └── metrics.json        final evaluation numbers
├── data/sms/               UCI SMS Spam Collection (5,574 SMS)
├── data/bangla_sms/        Bangladeshi SMS set: train 4,903 / validation 701 / test 1,401 (smish / normal / promo)
└── android/                Kotlin + Jetpack Compose app
    ├── app/src/main/assets/{email,sms}.pgm   exported models (~100k terms each)
    └── keystore/phishguard.jks               signing key (not in git, see "Build from source")
```

**Download the app:** the ready-to-install APK is on the repository's **Releases** page.

**Datasets:** the UCI and Bangladeshi SMS sets are in `data/`. The CEAS-08 email set
(`CEAS_08.csv`, about 70 MB) is not in the repository. It is available on Kaggle
(search for `CEAS_08.csv`); download it before retraining the email model.

## 1. Model improvements (vs. the CSE475 notebook)

| Change | Why |
|---|---|
| Word 1–2-grams (50k) + character 3–5-grams (50k), sublinear TF | catches obfuscated spellings (`v1agra`, `paypa1`) and phrases |
| URL / e-mail / number / money normalisation (`urltok`, `numtok`, …) | generalises across campaigns instead of memorising domains |
| URL feature computed from the text itself | the notebook trained on a 0/1 column but the app sent a *count* (train/serve mismatch) |
| Linear SVM (Platt-calibrated) **+** Multinomial NB, combined | SVM is most accurate on known spam; NB catches **new campaigns** |
| Temporal evaluation (train on older mail, test on newer) | a random split hides how the model does on future mail |
| TF-IDF fit on training data only | the notebook fit on all data (leakage) |
| Linear models only | runs on the phone, no server, no upload of your messages |

Email results (CEAS-08, 80/20):

| Model | Random split acc | Temporal split acc |
|---|---|---|
| Notebook Random Forest (TF-IDF 3000 + urls) | 99.64% | ~80% |
| Linear SVM, word+char | 99.91% | 81.7% |
| **PhishGuard: max(SVM, NB)** | **99.85%** | **99.57%** |

The temporal drop of the old model was almost entirely one unseen campaign: 1,428 fake
"CNN Alerts" emails from 8 Aug 2008. Naive Bayes recognises them; the combined model keeps both strengths.

### SMS model: English + Bangla

The SMS model is trained on the UCI SMS Spam Collection **plus the Bangladeshi SMS set**
(Bengali script, Banglish, code-mixed and English). There, `smish` counts as a threat and
`normal` and `promo` as not a threat, so ordinary promotions do not raise alerts. The word
tokenizer keeps Bengali vowel signs and the virama (hasanta) inside words; the default
tokenizer broke Bengali words apart.

Bangladeshi SMS **official test set** (1,401 SMS, never used in training for these numbers):

| SMS model | Accuracy | Precision | Recall | Promos flagged |
|---|---|---|---|---|
| Previous app model (UCI only) | 70.5% | 61.2% | 71.5% | 55% |
| UCI + Bangla train | 99.0% | 97.9% | 99.6% | 2.6% |
| + Bengali-aware tokens | 99.1% | 98.1% | 99.8% | 2.3% |
| **+ settings tuned on the validation split (shipped)** | **99.4%** | **98.8%** | **99.6%** | ≤ 2.0% (7 false alarms in total) |

The settings (SVM strength C=1.0, SVM only) were chosen on the Bangla **validation** split
(701 SMS) with `ml/tune_sms.py`. The test split was used only once, for the row above.
Validation accuracy is 99.1%. By language on the test split: Bengali 99.4%, Banglish 99.2%,
CodeMix 99.7%, English 99.1%. UCI held-out accuracy is 99.1% (2 false alarms in 966 normal SMS).
The shipped model is then retrained on all of UCI + Bangla train + validation + test.
Exact numbers are in `ml/metrics.json`.

**Caveats.** CEAS-08 and UCI label *spam* (including promotions), not only phishing, while the
Bangla set separates promotions from smishing. Some promotional SMS may still show as
"Suspicious"; use the sensitivity setting and "Trust this sender". The Bangla set is small
(about 6k SMS), so new scam wording can still slip through. The red-flag rules (raw-IP links,
shortened links that ask for PIN/password/OTP) stay on as a backstop.

Re-train / re-export (the last argument, `sms` or `email`, retrains only that model):

```powershell
python ml/train_export.py CEAS_08.csv data/sms/SMSSpamCollection data/bangla_sms/train-00000-of-00001.parquet data/bangla_sms/test-00000-of-00001.parquet android/app/src/main/assets android/app/src/test/resources ml
```

## 2. The app

* **SMS**: every incoming SMS is scanned on arrival (`SmsReceiver`). The inbox is scanned on first launch.
  Actions: reply, mark safe/threat, trust sender, open in the Messages app to delete/block.
  (Android only lets the *default* SMS app delete messages.)
* **Gmail**: App Password (IMAP) or Google sign-in, then new inbox mail is checked every 15 minutes (WorkManager) and on demand.
  Actions: move to Spam, Trash, reply, mark safe/threat, trust sender.
* **Notifications only for threats.** Sensitivity: Strict 40% / Balanced 60% (default) / Relaxed 80%.
* **Check any text**: paste it, or use *Share → PhishGuard* from any app.
* Each verdict shows *why*: the model's strongest warning words plus red flags.

### Install

1. Copy `PhishGuard.apk` to the phone and open it. Allow "install unknown apps" when asked.
2. Open PhishGuard and allow SMS + notification permissions.
   On Android 13+, if SMS permission is greyed out: *Settings → Apps → PhishGuard → ⋮ → Allow restricted settings*, then try again.

### Gmail setup

There are two ways to connect Gmail (Email tab):

**Option 1: App Password (easiest, about 2 minutes, no Google Cloud).**

1. Turn on 2-Step Verification for the Google account, if it is off.
2. Open <https://myaccount.google.com/apppasswords> (the app has a button for it),
   type a name such as `PhishGuard` and press **Create**.
3. In PhishGuard, enter the Gmail address and the 16-letter password, then tap **Connect**.

The app then reads mail over IMAP (`imap.gmail.com`) and sends replies over SMTP (`smtp.gmail.com`).
The App Password is stored encrypted with an Android Keystore key and deleted on *Disconnect*.
You can revoke it at any time on the same Google page. If the App Passwords page says the setting
is not available, the account is a work or school account whose admin has turned it off, or
2-Step Verification is still off.

**Option 2: Sign in with Google (one-time Google Cloud setup, about 10 minutes).**
If this fails, the app now shows the exact reason, such as "error 10 = OAuth client missing or SHA-1 wrong".

Google only gives Gmail API access to apps registered in Google Cloud:

1. Go to <https://console.cloud.google.com/> and create a project (e.g. "PhishGuard").
2. *APIs & Services → Library* → enable **Gmail API**.
3. *APIs & Services → OAuth consent screen* → User type **External** → fill in the app name and your email.
   Under **Test users** add the Gmail address you will use. (Leave the app in "Testing".)
4. *APIs & Services → Credentials → Create credentials → OAuth client ID* → type **Android**:
   * Package name: `com.phishguard.app`
   * SHA-1 certificate fingerprint: `05:F5:73:88:EF:EA:6D:7D:37:4C:B2:18:B6:1D:4D:07:31:AA:9C:4A`
5. In the app: **Email** tab → *Sign in with Google* → choose the test-user account → allow access.

Scopes requested: `gmail.modify` (read, move to Spam/Trash) and `gmail.send` (replies).
Messages are analysed on the phone; nothing is sent to any server except Google's own Gmail API.

### Build from source

Requirements: JDK 17+ and the Android SDK (platform 34, build-tools 34).

```powershell
cd android
.\gradlew.bat testDebugUnitTest assembleRelease
```

The APK is written to `android/app/build/outputs/apk/release/app-release.apk`.
`PhishModelParityTest` checks that the Kotlin model gives the same probabilities as scikit-learn.

The signing keystore (`android/keystore/phishguard.jks`) is deliberately not committed.
With it, builds have the SHA-1 registered for Google sign-in. Without it (a fresh clone),
builds are signed with the Android debug key. Everything works, including Gmail through an
App Password, but *Sign in with Google* would need that key's SHA-1 registered instead. Get it with:

```powershell
keytool -list -v -keystore $env:USERPROFILE\.android\debug.keystore -storepass android
```
