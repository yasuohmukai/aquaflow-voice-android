# AquaFlow Voice for Android

**Aqua Voice** のような**圧倒的な反応速度（0.3〜0.5秒）**と**高精度なAI意図整形（フィラー除去・言い直し修正・文脈最適化）**を Android 上で実現する、自作 Push-to-Talk 音声入力アプリです。

## 主な特徴

1. **物理ボタン Push-to-Talk（音量ダウンキー長押し）**
   - **長押し（デフォルト 220ms 以上）**: 軽い振動フィードバックとともに録音開始し、**指を離した瞬間にAI整形してカーソル位置へ即ペースト**します。
   - **短押し（カチッと1回押す）**: 通常のAndroid音量変更＋純正音量スライダーがそのまま動作するため、日常操作を邪魔しません。
   - オプションで「テキスト入力欄にフォーカスがある時のみ有効化」や「画面端のドラッグ可能なフローティング録音ボタン」も利用可能です。
2. **録音中のリアルタイム文字起こしプレビュー（フローティングバー表示）**
   - キーボードや入力欄のフォーカスを一切奪わない `TYPE_ACCESSIBILITY_OVERLAY` フローティングバーに、60fps の音声波形と逐次プレビューテキストを表示します。
   - 話し終えてから少し間を置いてボタンを離した場合、**プレビュー済みの文字起こし結果を再利用して冗長なSTT通信をスキップ**し、約 0.15〜0.25秒で即ペーストします。
3. **3種類の爆速クラウドAIパイプライン（Groq & Google Gemini）**
   - **Groq 超高速モード（推奨）**: `whisper-large-v3-turbo` + `llama-3.3-70b-versatile`
   - **Groq + Gemini ハイブリッド**: Groq で超高速リアルタイム文字起こし ＋ `gemini-2.5-flash`（`thinkingBudget: 0` 設定で思考遅延ゼロ）で自然な日本語整形
   - **Gemini Audio+LLM 一発処理**: `gemini-2.5-flash` に WAV 音声を直接入力し、声のニュアンスから言い直し（「明日、あ、やっぱり明後日」→「明後日」）やフィラー除去を一発実行
4. **低遅延＆ハルシネーション防止エンジニアリング**
   - **HTTP/2 & TLS 1.3 事前ウォームアップ**: ボタンを押した瞬間にバックグラウンドで API サーバーへの TLS ハンドシェイクを完了させるため、ボタンを離した瞬間の通信待ちを 150〜300ms 短縮。
   - **インメモリ 16kHz WAV + RMS VAD 無音トリミング**: ディスクI/Oゼロでメモリ上にWAVを生成し、前後の無音を自動カット。Whisper 特有の無音ハルシネーション（「ご視聴ありがとうございました」等）も自動ブロックします。
   - **カスタム辞書 & アクティブアプリ文脈適応**: Slack / LINE（チャット）、Gmail（ビジネスメール）、Notion / Keep（メモ・箇条書き）、GitHub / AIアプリ（英語技術用語）を自動判別して文体を最適化します。

---

## ビルドとインストール方法

### 1. APK のビルド
```bash
./gradlew testDebugUnitTest assembleDebug
```
生成先: `app/build/outputs/apk/debug/app-debug.apk`

### 2. Android 実機へのインストール
USBデバッグ接続した Android スマホへ `adb` でインストールするか、`app-debug.apk` を Google ドライブ等でスマホへ転送して開きます。
```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

### 3. アプリ初期設定（約1分）
1. **APIキー登録**:
   - [Groq Console](https://console.groq.com/keys)（無料枠あり）または [Google AI Studio](https://aistudio.google.com/apikey) で取得した API キーを「エンジン & API」タブに入力（端末内 AES-256 `EncryptedSharedPreferences` に暗号化保存されます）。
2. **マイク権限を許可**: ホーム画面の「許可する」をタップ。
3. **ユーザー補助サービスをON**:
   - ※ **Android 13 / 14 / 15 以降の注意点**: APK を直接インストールした場合、最初だけ「ユーザー補助」で項目がグレーアウトすることがあります。その場合は **Androidの「設定」→「アプリ」→「AquaFlow Voice」→ 右上のメニュー「︙」→「制限付き設定を許可」** を押してから、再度ユーザー補助で **「AquaFlow 高速音声入力」** を ON にしてください。
