# Firestore → D1（F1、調整役用）

ルートで実行する。対象は Firebase Auth に Google 連携済みの利用者が 1 人だけいるプロジェクト。
全端末の送信と拡張の保留を確認し、Firestore を読み取り専用にしてから始める。
D1 はスキーマ適用済みで空のものを使う。照合が終わるまで書き込みを再開しない。

1. 一時鍵の JSON 本文は利用者が fnox set FUTABA_FIREBASE_SA の非表示入力で登録する。
   鍵ファイルや引数は使わない。fnox exec -- node scripts/migrate/export.mjs を実行する。
   server/import/ は新規作成する。既存なら停止する。SQL は個人データを含むため共有しない。
   Dropped labelIds は存在しないラベルとの関連数。SQL limit は 1 文が 100,000 バイト以上。
   エラー時は対象 ID を確認し、途中のファイルを適用しない。
2. 調整役が対象を確認して cf d1 migrations apply <ID> --dir server/import --table import_log を実行する。
   中断時は同じファイルで再開する。再生成すると epoch が変わる。既存の行は上書きしない。
3. node scripts/migrate/verify.mjs --sql が出す JSON（4 文）を 1 引数で渡す。
   ローカルでは `cf d1 raw <ID> --local --batch '<JSON>'` を使う。
   リモートでは調整役が対象を確認して `cf d1 raw <ID> --batch '<JSON>'` を使う。
   JSON 出力をリポジトリ外の非公開ファイルに直接保存する（UTF-8、PowerShell 7.4 以降の > など）。
   配列または result 配下に 4 個の results が必要。列名と行配列の組、行オブジェクト配列の両方に対応する。
   本文は NUL 以降も照合できるよう hex で取得する。出力を端末やログに流さない。
4. fnox exec -- node scripts/migrate/verify.mjs <外部JSONパス> を実行する。
   表ごとに移行元件数、移行先件数、差分 ID を表示する。epoch は空でないことを確認する。
   終了コード 1 なら移行を止める。成功後は一時鍵を失効させ、SQL と JSON を安全に片付ける。

ローカル検査は node --test scripts/migrate/sql.test.mjs。実データも鍵も不要。
node --test scripts/migrate/local.test.mjs で一時ディレクトリの D1 に作り物のデータを入れ、途中再開・再適用・照合を検査する。
ローカル検査で --local を外さない。
