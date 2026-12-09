# Nutrition Bridge

Chat with your AI about what you ate — the nutrition data lands in Health Connect.

[日本語版はこちら](#日本語)

## What it does

You tell your AI assistant (Muse, ChatGPT, Claude, …) what you ate, in plain words.
The AI writes one small JSON file per meal into a folder in **your own Google Drive**.
Nutrition Bridge watches that folder and imports each meal into **Health Connect**
on your phone — automatically, in the background. No server, no account with us,
no copy-paste.

## Why

Existing nutrition apps either cap AI/chat logging, lack an API for your AI to
write to, or keep your data on their servers. Nutrition Bridge is a dumb pipe
with a strict format: the intelligence lives in the AI you already talk to,
the data lives in your Drive and your phone.

## Setup (about 5 minutes, once)

1. Install the app (APK from Releases, or build from source).
2. Open it and grant Health Connect **nutrition write** permission.
3. Sign in with your Google account. The app creates a `NutritionBridge`
   folder in your Drive and places `FORMAT.md` in it.
4. Tell your AI once: "Read the FORMAT.md in my NutritionBridge Drive folder
   and log my meals there." (Each AI's memory/custom instructions hold this
   one line; the format itself lives in the folder.)

After that, just talk: "I had a curry bread and yogurt this morning."

## How it works

- AI writes `NutritionBridge/inbox/<datetime>_<uuid>.json` (format: see FORMAT.md).
- The app imports new files roughly every 15 minutes, writes a NutritionRecord
  to Health Connect, and moves the file to `processed/` (never deletes it).
- Duplicates are prevented by the UUID / Health Connect client record ID.

## Privacy

- No server. Nothing is sent anywhere except between your Drive, your phone,
  and the AI you chose to talk to.
- The app asks for Google Drive access (to read the inbox folder) and Health
  Connect nutrition **write** only — it never reads your health data.
- No analytics, no ads SDKs.

## Build

Android, Kotlin. Health Connect client 1.1.0-alpha10.
Release builds are signed with the project's fixed release key, so updates
install over previous versions.

## Status

Personal-use first. Public release in preparation.

---

## 日本語

AIに食べたものを話すだけ。栄養データが Health Connect にたまります。

### 仕組み

- AIが、あなたの Google Drive の `NutritionBridge/inbox/` に食事JSONを1食1ファイルで置きます
- アプリが約15分ごとに取り込み、Health Connect に NutritionRecord を書いて、ファイルを `processed/` へ移します（消しません）
- サーバーはありません。データはあなたの Drive とスマホの中だけにあります

### セットアップ（初回だけ、約5分）

1. アプリを入れる（Releases の APK、またはソースからビルド）
2. Health Connect の栄養「書き込み」許可を与える
3. Google アカウントでサインイン（フォルダと FORMAT.md は自動で置かれます）
4. 使っているAIに一度だけ伝える:「私の Drive の NutritionBridge フォルダにある FORMAT.md を読んで、食事をそこに記録して」

あとは普通に話すだけです。「今朝はヨーグルトとカレーパンを食べた」
