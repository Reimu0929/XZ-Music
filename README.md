# XZ Music

私が私用で適当に作ったミュージックプレイヤーです。
AI製かつ検証環境がXperia XZしかないので使用は推奨しません。
勝手に使ってもらって構いませんが、利用は自己責任ですしサポートも一切できません。

日本語ローカル音楽プレーヤーです。ライブラリと検索の2タブ、ジャケット表示、ミニプレーヤー、イコライザー、通知・ロック画面操作を備えています。

## Xperiaでの使い方

1. デバッグAPKを端末にコピーしてインストールし、初回起動時にストレージの読み取りを許可します。
2. 本体またはmicroSDの Music フォルダーに曲をコピーします。通常の曲はAndroidのメディアスキャン後、「再読込」で一覧に反映されます。iTunes転送フォルダーは下記の配置にすると直接読み込めます。
3. 画面下中央の「再生画面」からプレーヤーを開けます。ジャケットを左にスワイプするとビジュアライザーに切り替わり、右にスワイプするとジャケットに戻ります。初回のバー表示には録音権限が必要です。イコライザーは右上の「⋮」から直接開けます。再読込やジャケット変更は「⋮」から「設定」を開いて選びます。
4. ロック画面に曲が出ない場合は、端末設定でXZ Musicの通知とロック画面での通知表示を確認してください。

音声の解析は、再生中にビジュアライザーを表示している間だけ動作します。音源と同じフォルダーの `cover.jpg` や `folder.jpg` を追加・変更したときは、ライブラリを再読込してください。

## プレイリスト再生と続きからの再生

- 1曲リピートは同じ音源を開いたまま繰り返します。通常再生では次の1曲だけ先に準備し、手動スキップと自動送りで使います。一時停止やイヤホン切断時には先読みを解除します。
- 曲順・曲内位置・シャッフル・リピートを保存します。次回起動時は一時停止状態で復元し、再生ボタンで再開できます。通知を消すなど明示的に停止したキューは復元しません。
- 自動送りで音源を開けないときは次の曲へ進みます。複数曲が続けて読めない場合やSDカードを取り外した場合は、キューを残して停止します。
- プレイリストの並べ替えは各リスト別に保存します。転送時の順番に戻す場合は「設定」→「並べ替え」→「元の順序」を選びます。

[遅延の調査結果とXperia XZでの測定方法](docs/playback-optimization.md) に、変更前後の比較、先読みを使える条件、デバッグ版の時間ログについてまとめています。

## ボカコレのプレイリストを保存する

Windows版Python 3.9以降（Tk付き）で「ボカコレから保存.pyw」を開きます。プロジェクト直下の `yt-dlp` フォルダーに yt-dlp.exe、ffmpeg.exe、ffprobe.exe をそろえてください。見つからない場合は yt-dlp.EX/appsettings.json の ytDlp.binaryDir、次に PATH 上の yt-dlp.exe と同じフォルダーを探します。既存の yt-dlp.conf とCookieは使用しません。

1. 公開マイリストのURL（`https://www.nicovideo.jp/my/mylist/数字?ref=...` など）を貼り「一覧を取得」を押します。複数の動画URLを1行ずつ貼る方法にも対応します。動画URLを直接貼るときはリスト名で更新対象を識別するので、別リストには別の名前を指定してください。
2. 曲順と保存先を確認し「保存して記録」を押します。取得が許可された音源だけに使用してください。ログインが必要な作品は対象外です。
3. 保存先の `XZVocacolle` 内に M4A の `Audio`、曲順と曲情報の `library.json`、実行履歴の `history.jsonl` ができます。履歴タブは最新500件を表示し、行のダブルクリックで元URLとエラーを確認できます。
4. SDカードでは Music を保存先に指定します。PCから転送する場合は端末の Music/XZVocacolle に Audio をコピーし、最後に library.json をコピーします。履歴の転送は不要です。この版のAndroidアプリで「再読込」すると、iTunesのリストと一緒に表示されます。

再実行時はSHA-256が一致する保存済み音源を再利用します。同じマイリストはURLのIDで更新し、曲の重複と順番を維持します。中断時も保存済みの曲は残ります。途中で取得に失敗した場合、新しいリストには成功した曲だけを登録し、既存リストは以前の曲順を維持します。リストから外した曲のファイルと曲情報は自動削除しません。

## iTunesから転送する

Windows用Python 3.9以降を使用します。転送元はiTunesのXMLとローカル音源です。iTunes側で曲順などを変更した後は、ライブラリXMLを更新して転送を繰り返します。クラウド上にしかない曲、DRM付き音源、ビデオは対象外です。再生できるコーデックは端末に依存します。

Windowsではプロジェクト直下の「iTunesから書き出す.pyw」をダブルクリックするとGUIが開きます。初期状態では全曲とユーザー作成のプレイリストを書き出します。「iTunes標準」のリストは必要なものだけクリックして追加できます。「全曲」のチェックを外すと、選択したリストに含まれる曲だけを書き出します。書き出す前に曲数・音源の合計サイズ・空き容量と保存先を確認してください。カードリーダーにSDカードを挿した場合は、保存先にそのドライブを選ぶと Music/XZMusic に直接書き出します。引数なしの `python tools/export_itunes.py` でも同じGUIを開けます。

~~~powershell
python tools/export_itunes.py --preview
python tools/export_itunes.py --playlist "お気に入り" --output build/transfer
~~~

プレイリスト名はiTunesの表示名に置き換えます。複数指定でき、省略すると全曲が対象になります。旧ドライブの音源が別の場所にあるときは、次のように元と現在のディレクトリを対応付けます。

~~~powershell
python tools/export_itunes.py --map "I:\Music" "D:\Music" --preview
~~~

USBのファイル転送で、出力された **XZMusic** フォルダーを本体またはmicroSDの **Music** の直下にコピーし、「再読込」を押します。配置は次の通りです。

~~~text
Music/
  XZMusic/
    library.json
    Audio/
~~~

再転送ではAudioを先にコピーし、library.jsonを最後に上書きします。同じ永続IDの音源を複数プレイリストで共有し、曲順とリスト内の繰り返しを保持します。転送対象から外れた曲は、更新後のアプリ一覧から外れます。以前の音声ファイルは転送先に残るため、32 GBの空き容量には転送前に余裕を確保してください。

再転送時は既存の音源も SHA-256 で照合し、内容が異なるファイルをコピーし直します。SD カードの読み取り時間を短縮したい場合は、GUI の「転送先の音源を照合」を外すか、CLI に `--fast` を指定できます。高速モードではサイズと更新日時が一致する転送先に保存済みの照合結果を使います。

## ビルドとテスト

GitHubでは「Actions」タブの「Android build」が `main` へのプッシュとプルリクエストで実行されます。「Run workflow」から手動でも実行できます。ビルド完了後、実行結果の「Artifacts」から `XZ-Music-debug` をダウンロードできます。

Android Studioでこのフォルダーを開き、appをビルドします。SDK Platform 37.0、Build Tools 36.0.0、Gradle Wrapper 9.4.1を使用します。アプリの最小APIは24、対象APIは28です。Xperiaへの直接インストールを想定し、Google Playの対象APIに関するLint検査は警告として表示します。

初回ビルド前にプロジェクト直下に `local.properties` を作成し、SDKのパスと署名キー情報を記述してください。`local.properties` は `.gitignore` に含まれており、リポジトリにコミットされません。キーストアは `app/keystore/` に配置し、このディレクトリも Git 管理外です。

```properties
sdk.dir=C\:\\Users\\<ユーザー名>\\AppData\\Local\\Android\\Sdk
keystore.file=keystore/xz-music.keystore
keystore.password=<キーストアパスワード>
keystore.key.alias=<エイリアス>
keystore.key.password=<キーパスワード>
```

`keystore.file` は `app/build.gradle` からの相対パスです。パスワードやエイリアスを含む `local.properties` は他人と共有しないでください。

WindowsのPowerShellからもビルドと転送ツールのテストを実行できます。

~~~powershell
.\gradlew.bat :app:assembleDebug :app:assembleRelease
python -m unittest discover -s tools -v
~~~

デバッグ版は `app/build/outputs/apk/debug/app-debug.apk` に出力されます。リリース版はR8でコードとリソースを最適化し、`app/build/outputs/apk/release/app-release-unsigned.apk` に出力されます。リリース版のインストールには署名が必要です。

Pythonのテストは一時ファイルと模擬データを使い、転送先の照合、曲順と重複、コピー中の変更や中断、ボカコレの保存履歴などを確認します。実際の音源やダウンロードは不要です。

検索結果とアルバム順のテストにはJDK 17以降とAndroid SDKを使います。`ANDROID_HOME` はSDKの場所に設定してください。

~~~powershell
$androidJar = "$env:ANDROID_HOME\platforms\android-37.0\android.jar"
New-Item -ItemType Directory -Force -Path build/library-tests | Out-Null
javac -encoding UTF-8 -cp $androidJar -d build/library-tests app/src/main/java/jp/xz/music/Library.java tools/LibraryTest.java
java -cp "build/library-tests;$androidJar" jp.xz.music.LibraryTest
~~~

ビルド後に、プレイリストの復元・重複曲・不足した音源の扱いもPC上で検査できます。デバッグビルドで生成されたリソース定義をコンパイル時に参照します。

~~~powershell
$androidJar = "$env:ANDROID_HOME\platforms\android-37.0\android.jar"
$rJar = "app/build/intermediates/compile_and_runtime_r_class_jar/debug/processDebugResources/R.jar"
$sources = (Get-ChildItem -Path app/src/main/java/jp/xz/music/*.java).FullName
New-Item -ItemType Directory -Force -Path build/playback-tests | Out-Null
javac -encoding UTF-8 -cp "$androidJar;$rJar" -d build/playback-tests @sources tools/PlaybackStateTest.java
java -Xmx128m -cp "build/playback-tests;$androidJar" jp.xz.music.PlaybackStateTest
~~~
