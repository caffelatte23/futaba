---
name: futaba-controller
description: Futaba の実装を調整役（Opus）として進めるときの手順。タスクの割り振り、Codex/Sonnet の起動、レビューの往復、端末検査の直列化、PR マージ、チケット完了時の skills 見直しまで。
---

# Futaba: 調整役の手順

## 役割分担

- 実装は Sonnet（Claude サブエージェント）と Codex（`codex exec`）。調整役はコードを書かない（衝突の機械的な解消は可）。
- レビューは実装と別モデル。手順は `futaba-review`、実装側は `futaba-task` を必ず読ませる。
- 担当は Issue ラベル `agent:sonnet` / `agent:codex`。進捗台帳は `.superpowers/sdd/<バージョン>/progress.md`。

## 1タスクの流れ

1. ブランチを main から作る（Sonnet・文書: リポジトリ本体、Codex: `git worktree add ../futaba-codex`。新しい作業フォルダには本体から `android/local.properties` と `android/app/google-services.json` を写す（無いと pre-push の検査が落ちる）。使い終わった作業フォルダとブランチは削除する。Chrome 拡張は本体の `extension/.output/chrome-mv3` から読み込んでいるので、本体のフォルダは消さない）。
2. brief を抜き出し、指示に「`futaba-task` を読む」「端末を使うか否か」「触ってよい範囲（並行作業との衝突回避）」を必ず書く。
3. Codex は `codex exec --dangerously-bypass-approvals-and-sandbox -C <worktree> -o <final.md> "<prompt>" < /dev/null` をバックグラウンドで実行し（`< /dev/null` が無いと stdin 待ちで止まる）、`-o` のファイルを見張る処理を別に付ける（プロセスが終了しないことがある）。利用上限に達したら時刻を記録し、解除後に再開する（Sonnet も同じ。止まったサブエージェントは SendMessage で再開し、成果物のファイルやコミットが増えたことで動いていると確かめる）。
4. レビュー → CHANGES_REQUESTED なら同じ実装担当に修正（3回まで）、4回目からは別モデルに交代。受け入れる残余リスクは台帳に Ruling として記録し、次のレビューに「再提起しない」と渡す。
5. リリース前（R8 やビルド設定の変更時も）は、`assembleRelease` をデバッグ鍵で仮署名して実機で起動し `adb logcat -b crash` が空であることを確認する（デバッグ版では出ない R8 の不具合があったため、#51）。
6. Firestore・端末に関わる変更は、他のエージェントが端末を使っていないときに調整役が `pnpm check:device` を走らせる（instrumentation の衝突・アプリの再インストールで落ちるため直列化）。
7. main に rebase（CHANGELOG の衝突は両方の行を残す）→ `ship.sh` にレビュー記録を**絶対パス**で渡す（スクリプトが作業フォルダへ cd するため。push で pre-push 検査 → PR 作成 `Closes #N`、実機確認が残るものは `CLOSE=Refs` → レビュー記録をコメント → squash マージ）。
8. **チケット完了時に skills を見直す（必須）**: そのタスクで新しく繰り返し起きた問題・指示を `futaba-task` / `futaba-review` / この skill / AGENTS.md に反映するか判断し、台帳に「skills 見直し: 変更なし / 変更内容」を1行残す。静的に検査できるものは skills ではなく検査（lint・`scripts/`）に足す。

## 運用上の決まり

- `gradlew --stop` は誰も作業していないときに調整役だけが実行。
- エミュレータは必要なときだけ起動（メモリ不足で自動停止される）。`check:device` は Firestore・Auth のテストが `10.0.2.2` を使うのでエミュレータで走らせる。実機はデバッグ版と同じ applicationId の利用者のリリース版が入っているため、テストにはアンインストールが要る（利用者の許可が必要）。
- `connectedDebugAndroidTest` はつながっている全端末に入れる。実機がつながったままならエミュレータで走らせる前に `adb disconnect` するか `ANDROID_SERIAL` を指定する。
- 実機確認用のビルドはリリース版を `adb install -r` で上書き（データは残る）。拡張に触れた PR のマージ後は `pnpm --filter extension build` してから、利用者に `chrome://extensions` で再読み込みを頼む（ビルドし忘れで古いポップアップのまま確認を頼んだことがある）。
- 同じ作業フォルダで実装担当が作業中にブランチを切り替えない（`git checkout main` 等は別の作業フォルダか作業後に）。
- 画面の見た目を変えるタスクは、レビュアーがデザインボードを読めないことがある。ボードの該当マークアップ（生成元 `gen.js` の該当行）をレビューの入力に渡し、数値の照合を頼む。マージ前に調整役が実機のスクリーンショットをボードと見比べる。
- 同時に動かすエージェントは2本まで（15.6GB のメモリでエミュレータ・Gradle・Firestore エミュレータが重なると OS に自動停止される）。Gradle を使う作業（実装・ship・check:device）は1本ずつ、読むだけのレビューは並べてよい。
- Gradle の作業が終わるたびに `gradlew --stop` と Kotlin デーモンの停止をする（残ったデーモンだけで約3GB）。
- `check:device` は他に何も動いていないときに、エミュレータを `-memory 1536 -no-window` で起動して走らせる（v1.2 ではこれで自動停止されずに通った）。**エミュレータを動かす間は、他のエージェントの実装・Gradle・workerd を一切並べない**（並べて 3 つまとめて自動停止された）。読むだけのレビューは可。別のプロジェクトの Gradle が動いていると単独でも止まるので、始める前に `java` のプロセスを確かめる。エミュレータは 1 つだけ（2 つ目が残っていて 2.8GB 使っていたことがある）。終わったら `adb devices` で `emulator-*` が残っていないことを確かめる
- タスク完了時と自動停止が起きたときに後片付け: 親のいない Firestore エミュレータ（cloud-firestore-emulator の java）・Gradle/Kotlin デーモン・エミュレータを確認し、誰も作業していなければ止める。コマンドラインまで確認し、ユーザーのアプリ（Claude/Codex/ChatGPT デスクトップ等）は止めない。
- `ship.sh` は `CLOSE=Closes` か `CLOSE=Refs` を必ず付けて実行する（未指定ならスクリプトが止まる）。

## 積み重ね PR（v2 から）

- 1 Issue ＝ 1 ブランチ ＝ 1 PR。スタックは `gh stack` で作る。最初の段で `gh stack init <ブランチ>`、次の段は一番上の段にいる状態で `gh stack add <ブランチ>`。実装担当にはそのブランチを渡す。実装担当はコミットまでで、`gh stack` は調整役だけが使う
- PR は `gh stack submit` で作る（下の段が base になる）。レビューには、その段だけの差分（`git diff <下の段>..<この段>`）を渡す
- マージは下から 1 つずつ: 一番下を `ship.sh` で squash マージ → 残りを main に積み直す。**`gh stack sync` は squash 済みの段を積み直そうとして衝突する**ので、`git fetch` のあと `git rebase --onto origin/main <マージした段> <次の段>` で外し、上の段も順に積み直す。スタックが空になったら `gh stack unstack --local` で追跡を消し、次の段は `gh stack init` から始める → 次の段で `pnpm check`（push の検査）→ 次を `ship.sh`。`ship.sh` は base が main でなければ止まる
- 未承認の段は 2 つまで。下の段を直したら `gh stack rebase` で上に反映し、上の段のレビューに「下の段が変わった」と伝える
- 積み直しで衝突したら、調整役が機械的に解消する（CHANGELOG は両方の行を残す）。中身の判断が要る衝突は、その段の実装担当に戻す
- Issue が閉じたことを毎回確かめる
- 実装担当の作業フォルダで別の段の作業が進んでいるときは、`git worktree add` の一時フォルダ（パスは短く。長いと Windows で消せない。消すときは `Remove-Item -LiteralPath '\\?\<パス>' -Recurse`）から `ship.sh` を走らせる。pre-push の検査がその段の中身で走るようにするため

## Cloudflare（v2 から）

- **リモートの D1 に負荷試験をしない。** 確かめるのはローカルの D1（`--local`、`cf dev`、vitest）で。Free は D1 の読み取りが 500 万行/日で、受信のクエリの非効率に気付かず負荷試験をして上限に当たった（#150）
- クエリを変えたら、ローカルの D1 の `meta.rows_read` で読み取り行数を測るテスト（`server/test/reads.test.ts`）を通す
- リモートの使用量は `cf d1 insights queries --database-id <ID> --order-by rows_read` で見る

## 秘密情報（v2 から）

- 秘密情報は fnox で扱う（キーチェーンか 1Password）。値の登録は利用者が `fnox set <名前>` を自分で打つ。会話に値を貼ってもらわない・コマンドの引数に値を書かない
- 使うときは `fnox exec -- <コマンド>` で環境変数として渡す。`fnox get`・`export`・`env`・`list --values` は使わない。確認は `fnox list`・`fnox check --all`
- Worker への初回デプロイは `fnox exec -- pnpm --filter server deploy:<mode>`（秘密情報を一時ファイルで渡し、終わったら消す）。2 回目以降の秘密情報の更新は `secrets:<mode>`
- Worker の秘密情報は `fnox exec -- sh -c 'printf %s "$名前" | cf workers secrets update 名前 --worker <Worker> --type secret_text'` の形で入れる（値を画面に出さない）
- `.dev.vars` と `server/.env.<mode>` には秘密でない値（手元用のダミー、D1 の ID など）だけを置く
- 本番（リモート）の D1 と Worker に書く操作は、調整役が `server/package.json` のスクリプトからだけ行う。`cf d1` は何も付けないとリモートに書き、対話できない場所では確認に自動で同意するため
- `ship.sh` の後片付け（ブランチの削除など）は、`ship.sh` の成功を確かめてから `&&` でつなぐ（失敗したのにブランチを消したことがある）。実装担当の「直した」という報告は、コードを grep して確かめる（入っていなかったことがある）
- Codex の利用上限に当たったら、作業フォルダの未コミットの変更を確かめ、別のブランチに切り替えない（切り替えて持ち越したことがある）
- `.superpowers/` は gitignore。台帳・brief・report・review はそこに置く。
