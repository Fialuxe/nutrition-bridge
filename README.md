# Nutrition Bridge

**Talk to the AI you already use about what you ate. The nutrition data lands in Health Connect.**

No new app to open. No food database to search. No second subscription.
You say "I had a curry bread and a yogurt this morning" — your chat AI turns that
into a structured record, drops it in a folder in **your own Google Drive**, and
this app carries it into **Android Health Connect**, where all your other health
data already lives.

[日本語の説明は下半分にあります](#nutrition-bridge-日本語)

---

## The problem

Food logging fails for a boring reason: **logging is a hassle.**

- Searching a database and fixing portions for every meal takes minutes, several
  times a day. Retention research on food journals is brutal — in one study of
  189,770 users of a free photo food journal, only 2.58% were still active after
  a week.
- AI logging exists, but it is paywalled or capped. Kalori (Japan) limits free
  chat-based logging to 10 meals/week and charges ¥960/month beyond that — on
  top of the chat AI subscription you already pay for. あすけん gates its AI
  image/voice logging behind Premium.
- Apps that do log well keep the data in their own silo. What reaches Health
  Connect, if anything, is usually just calories and PFC — while Health
  Connect's NutritionRecord supports ~40 nutrient fields.
- Cronometer has the best micronutrient data and no public API at all; its own
  forum has users asking for "a RESTful API I can call with Claude."

Meanwhile, the AI you already talk to every day *can* do the logging — it knows
what a curry bread is, it can read a manufacturer's official nutrition label,
and it can estimate a home-cooked meal from a fragment like "rice, two bowls,
mom's chashu-don." What it lacked was a **pipe**: a standard, dumb, reliable way
to write into Health Connect. That pipe is this project.

## The idea

Separate the three jobs that nutrition apps bundle into one silo:

| Job | Who does it |
|---|---|
| Interface & food knowledge | The chat AI you already use (Muse / ChatGPT / Claude / …) |
| Transport | A folder in **your** Google Drive (`NutritionBridge/inbox/`) |
| Storage | **Health Connect** on your phone, next to your sleep, steps, workouts |

The app itself is deliberately a *dumb pipe with a strict format*: it validates
each JSON file, writes a NutritionRecord, and files the record away in
`processed/`. It has no server, no account system, no food database, no
analytics. Intelligence lives in the AI; data lives with you.

```
you ──"curry bread and yogurt"──▶ chat AI ──meal.json──▶ your Drive/inbox
                                                              │ (≤ ~15 min)
Health Connect ◀──NutritionRecord── Nutrition Bridge app ◀───┘
      │
      └──▶ any app that reads Health Connect
```

## Why this shape

- **Zero running cost.** No server exists, so nobody has to fund one — which is
  why the basic function can be free without a subscription treadmill.
- **No lock-in.** Records end in Health Connect and the original JSON stays in
  your Drive (`processed/`). Leave any time; the data is already yours.
- **Any AI can write.** The format spec (`FORMAT.md`) lives *inside the Drive
  folder itself*, next to past meals that serve as examples. A brand-new AI
  conversation can read the folder and start logging correctly — no plugin, no
  MCP server, no vendor integration required. If an AI can write a file to
  Drive, it can use Nutrition Bridge.
- **Any app can read.** Because the sink is Health Connect, the records compose
  with sleep, activity, and body data in whatever analysis tool you prefer —
  including asking your AI "how has my nutrition been lately?"
- **Full nutrients, not just calories.** The format carries the full
  NutritionRecord field set: macros, fiber, sodium, vitamins and minerals in
  their proper units (mg/µg — a vitamin is never weighed in grams).

## How a meal record looks

One JSON file per meal. Meal type is required — without it, a missing meal is
indistinguishable from a skipped one.

```json
{
  "id": "uuid",
  "datetime": "2026-12-09T19:00:00+09:00",
  "meal_type": "dinner",
  "name": "Chashu-don (rice 2 bowls, chashu, atsuage, broccoli)",
  "energy_kcal": 808,
  "protein_g": 30.0,
  "total_fat_g": 23.0,
  "total_carbs_g": 116,
  "dietary_fiber_g": 4.0,
  "sodium_g": 0.85,
  "calcium_mg": 190,
  "potassium_mg": 700,
  "estimated": true
}
```

Values come from primary sources when a product is identifiable (the
manufacturer's published label). When it isn't — a home-cooked meal described
in a sentence — the AI estimates from the stated amount, the user's tendencies,
and context such as wake-up time, and marks the record `"estimated": true`.
Only what was actually eaten is recorded: noodle broth you didn't drink doesn't
count. The full spec is in [FORMAT.md](FORMAT.md).

## Status

- **v0.4 (personal build) — working end-to-end.** Google Drive API transport,
  background import every ~15 minutes, verified on a real device: a spoken meal
  report became a Health Connect record with no manual steps.
- **v0.5 (public version) — in progress.** The public build replaces the Drive
  API transport with Android's Storage Access Framework (pick the folder once).
  Reason, from a service-level review: the full-Drive OAuth scope is a
  *restricted* scope — unverified apps get a warning screen and a lifetime cap
  of 100 users, and the use case fits none of Google's approved Drive use
  cases. SAF needs no OAuth, no Cloud project, and no review. The v0.4 build
  remains for personal use.
- Design notes, research, and the release checklist live in `SPEC.md` and
  `release/`.

## Setup (public version)

1. Install the app.
2. Grant Health Connect **nutrition write** permission (write only — the app
   never reads your health data).
3. Pick your `NutritionBridge` folder once (in Drive or local storage). The
   app creates `inbox/` and `processed/` and places `FORMAT.md` there.
4. Tell your AI once: *"Read FORMAT.md in my NutritionBridge folder and log my
   meals there."*

After that, just talk.

## Privacy

No server. Nothing is sent to the developer or any third party; there are no
analytics or ad SDKs. The app reads only the folder you picked and writes only
nutrition records to Health Connect. See `release/PRIVACY.md`.

## Possibilities

This repository is one instance of a more general pattern, and it is written
down so the pattern can be found and reused:

- **AI as the interface, user-owned storage as the backend.** Any domain where
  a person can *describe* the data but hates *entering* it — symptoms, mood,
  spending, training — can use the same three-part split.
- **Other Health Connect data types.** The same pipe can carry water intake,
  body measurements, or anything else an AI can structure, with one spec file
  per type sitting in the folder.
- **Other transports.** Drive is a premise here, not a law: any folder an AI
  can write and a phone can read (Syncthing, iCloud Drive, a local folder for
  desktop AIs) fits the same protocol.
- **A personal dataset that outlives apps.** Because records accumulate in
  Health Connect and plain JSON in your own Drive, the dataset survives any
  single app — including this one.

If you build on this, or build the adjacent thing, that is the point.

## Build

Android / Kotlin. Health Connect client library. Release builds are signed
with the project's fixed release key from the first version, so updates always
install over previous versions.

---

# Nutrition Bridge （日本語）

**いつも使っているAIに、食べたものを話すだけ。栄養データが Health Connect にたまります。**

## 何が問題か

食事記録は「面倒くさい」から続きません。データベースを検索して量を直す作業を
1日数回。AIで記録できるサービスはありますが、無料枠に上限があったり
（Kaloriはチャット記録が無料で週10食まで、その先は月¥960）、
データがそのアプリの中に閉じたり、Health Connect に出るのがカロリーと
PFCだけだったりします。

## 仕組み

3つの仕事を分けています。

- 入力と食品の知識: あなたが既に使っているチャットAI
- 中継: あなた自身の Google Drive のフォルダ（`NutritionBridge/inbox/`）
- 保存先: スマホの Health Connect

アプリは「形式を守らせる、ただの管」です。サーバーも、アカウントも、
食品データベースもありません。形式仕様（FORMAT.md）はフォルダの中自体に
置かれるので、新しいAIの会話でもフォルダを読めば記録を始められます。

## 状態

- v0.4（個人用）: 実機で通し確認済み。Drive API中継、約15分ごとの自動取り込み
- v0.5（公開用）: 製作中。中継をSAF（フォルダ選択）方式に変更します。
  フルDrive権限は制限付きスコープで、未審査だと警告画面と利用者100人の
  上限が付き、公開には適さないためです

## プライバシー

サーバーなし。開発者にデータは届きません。解析SDKも広告も入っていません。
アプリは選んだフォルダだけを読み、Health Connect へは栄養の書き込みだけをします。
