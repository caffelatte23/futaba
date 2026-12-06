# Futaba MCP サーバー

PC 上で起動する読み取り専用の stdio サーバー。Futaba で使っている Google アカウントでログインすると、そのアカウントのメモを Claude Code や Codex から検索できます。

## Google Cloud で OAuth クライアントを作る

1. Google Cloud コンソールで、Futaba の Firebase と同じプロジェクトを開きます。
2. **Google Auth Platform** の **ブランディング** と **対象** を設定します。外部向けで公開ステータスが **テスト** の場合は、Futaba で使う Google アカウントをテストユーザーに追加します。
3. **クライアント** で **クライアントを作成** を選び、種類を **デスクトップ アプリ** にします。名前を入力して作成します。ログイン時は、アプリが選んだポートで `127.0.0.1` に戻ります。
4. クライアント ID とクライアント シークレットを控えます。[Google のデスクトップ アプリ向け OAuth 手順](https://developers.google.com/identity/protocols/oauth2/native-app)

## ログインする

1. リポジトリのルートで `mise exec -- pnpm install` を実行します。
2. `.env.example` をもとに `mcp/.env` を作ります。先頭の 4 項目には、拡張と同じ Firebase ウェブアプリの設定値を入れます。残りの 2 項目には、作成したデスクトップ OAuth クライアントの値を入れます。
3. リポジトリのルートで `mise exec -- pnpm --filter mcp login` を実行し、ブラウザで Futaba と同じ Google アカウントを選びます。ターミナルでログイン完了を確認します。

Google の更新トークンの保存先は Windows では `%APPDATA%/futaba-mcp/token.json`、macOS と Linux では `$XDG_CONFIG_HOME/futaba-mcp/token.json`（未設定なら `~/.config/futaba-mcp/token.json`）です。ログインをやり直すときは同じコマンドを実行し、起動中の MCP サーバーを再起動します。

## MCP クライアントに登録する

リポジトリのルートで `mise exec -- node -p "process.execPath"` を実行して Node の絶対パスを確認します。以下の Node と `mcp/src/index.ts` のパスを自分の環境に置き換えます。

### Claude Code

```sh
claude mcp add --transport stdio --scope user futaba -- "/path/to/node" "/path/to/futaba/mcp/src/index.ts"
```

`claude mcp list` で確認できます。[Claude Code の MCP 登録手順](https://code.claude.com/docs/en/mcp)

### Codex

`~/.codex/config.toml` に追加します。Windows のパスは `C:/...` と書けます。

```toml
[mcp_servers.futaba]
command = "/path/to/node"
args = ["/path/to/futaba/mcp/src/index.ts"]
```

Codex を再起動し、`codex mcp list` で確認します。[Codex の MCP 登録手順](https://developers.openai.com/codex/mcp)

## ツール

| ツール | 読み取れる内容 |
|---|---|
| `search_notes` | 本文とラベル名で検索します。`since` と `until` は PC の現地日付（`YYYY-MM-DD`）で、作成日が両端に一致するメモを含みます。作成日の新しい順に既定 50 件、最大 200 件を返します。ゴミ箱も検索するには `includeTrashed: true` を指定します。 |
| `list_labels` | ラベルを表示順に返します。件数はゴミ箱に入っていないメモの数です。 |
| `get_note` | `id` でメモを取得します。ゴミ箱のメモも取得でき、`deletedAt` が付きます。 |

メモ本文は呼び出し元の MCP クライアントに返ります。未ログイン時はツールの応答にログインコマンドが表示されます。

## Agent Skill

同梱の `futaba-notes` は、メモをラベルや期間で集め、要点と未決事項を整理して設計を始める手順です。対応ホストは `skills/list` で一覧を取得し、`skills/get` で指定 URI の情報を取得できます。`resources/read` で `skill://futaba-notes/SKILL.md` を読み、一覧または取得時に受け取った SHA-256 と照合します。[SEP-2640](https://modelcontextprotocol.io/seps/2640-skills-extension)

サーバーは stdio で MCP `2026-07-28` を交渉します。従来の初期化を使うクライアントも接続でき、`2025-11-25` などクライアントが対応する旧リビジョンでツールを使えます。

Claude Code での MCP Skills の表示は、`2026-07-28` で接続する v2 ランタイムと、セッション・モデル・アカウントの利用条件に依存します。`/mcp` で Futaba の Protocol 欄を確認し、スキルが表示されたら `/futaba:futaba-notes` で呼び出します。[Claude Code の MCP Skills 利用条件](https://code.claude.com/docs/en/mcp#use-skills-from-mcp-servers)

表示されない場合は、[同梱の SKILL.md](skills/futaba-notes/SKILL.md) を `~/.claude/skills/futaba-notes/SKILL.md` にコピーすると、ローカルスキルの `/futaba-notes` として使えます。メモの検索には Futaba MCP サーバーの登録が必要です。

Codex が MCP 経由でスキルを自動検出するかは未確認です。MCP リソースを読めるクライアントでは URI を指定して参照できます。ローカルスキルを使う場合は、[同梱の SKILL.md](skills/futaba-notes/SKILL.md) をホストのスキル用ディレクトリに `futaba-notes/SKILL.md` として配置できます。[Codex のスキル設定](https://developers.openai.com/codex/skills)
