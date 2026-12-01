# XZ Music

SoftBank版 Xperia XZ（Android 7.0、RAM 3 GB）向けの日本語ローカル音楽プレーヤーです。ライブラリと検索の2タブ、ジャケット表示、ミニプレーヤー、イコライザー、通知・ロック画面操作を備えています。

## Xperiaでの使い方

1. デバッグAPKを端末にコピーしてインストールし、初回起動時にストレージの読み取りを許可します。
2. 本体またはmicroSDの Music フォルダーに曲をコピーします。通常の曲はAndroidのメディアスキャン後、「再読込」で一覧に反映されます。iTunes転送フォルダーは下記の配置にすると直接読み込めます。
3. 画面下中央の「再生画面」からプレーヤーを開けます。ジャケットを左にスワイプするとビジュアライザーに切り替わり、右にスワイプするとジャケットに戻ります。初回のバー表示には録音権限が必要です。再読込、曲のイコライザー、ジャケット変更は右上の「⋮」から選べます。
4. ロック画面に曲が出ない場合は、端末設定でXZ Musicの通知とロック画面での通知表示を確認してください。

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

Android Studioでこのフォルダーを開き、appをビルドします。SDK Platform 37.0、Build Tools 36.0.0、Gradle Wrapper 9.4.1を使用します。アプリの最小APIは24、対象APIは28です。軽量化のため画面と再生にAndroid標準APIを使用しています。

~~~powershell
.\gradlew.bat :app:assembleDebug
python tools/test_transfer.py
~~~

Gradle版APKの出力先は app/build/outputs/apk/debug/app-debug.apk です。テストは一時ディレクトリに音源とXMLを作り、フォルダーの移動、曲順、再転送による重複、全音源が見つからない場合の既存インデックス保持を検証します。
