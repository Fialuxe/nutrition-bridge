# Nutrition Bridge — AI 向け形式仕様

このファイルは、チャットAI（Muse / ChatGPT / Claude 等）が Nutrition Bridge に
食事を記録するときの唯一の仕様です。会話の記憶に頼らず、記録のたびにこの仕様と、
フォルダ内の過去の記録ファイルを参照してください。

## 手順

1. 利用者が食べたものを伝えたら、栄養値を一次情報（メーカー公式ページ等）から引く。
   推測で値を埋めない。分からない項目は省略する。
2. 下記 JSON を作り、利用者の Google Drive の `NutritionBridge/inbox/` フォルダに
   1 食 1 ファイルで置く。ファイル名は `<datetime>_<id>.json`。
3. 置いたら、利用者には1行で報告する（品名と kcal）。

## JSON 形式

```json
{
  "id": "UUID を生成する",
  "datetime": "2026-12-09T16:00:00+09:00",
  "meal_type": "breakfast|lunch|dinner|snack|unknown のいずれか。不明なら省略可",
  "name": "食品名（利用者の言語で）",
  "energy_kcal": 469,
  "protein_g": 18.7,
  "total_fat_g": 13.3,
  "saturated_fat_g": 2.7,
  "total_carbs_g": 72.5,
  "sugar_g": 66.5,
  "dietary_fiber_g": 6.0,
  "sodium_g": 1.14,
  "source_url": "栄養値の引用元 URL"
}
```

- 単位は固定: エネルギーは kcal、たんぱく質・脂質・炭水化物・糖質・食物繊維・
  食塩類は g、ミネラル・ビタミン類は Nutrition Bridge の項目表に従う。
- 食塩相当量しか公表されていない場合は sodium_g = 食塩相当量 × 0.393 で換算する。
- 任意項目（ビタミン・ミネラル等）は、一次情報にあるものだけ足す。
- datetime は利用者のタイムゾーンで、食べた時刻。分からなければ当日の現在時刻。

## フォルダ内の自己復帰

- `inbox/` と `processed/` にある過去ファイルが、そのまま正しい出力の実例です。
  形式に迷ったら実例に合わせてください。
- この仕様ファイル自体もフォルダ内に置かれます。新しい会話では、まずこのファイルを
  読むことから始めてください。
