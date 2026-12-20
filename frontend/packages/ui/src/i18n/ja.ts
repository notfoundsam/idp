import type { Messages } from '.'
import type { en } from './en'

export const ja: Messages<typeof en> = {
  'dataList.actions': '操作',
  'dataList.rowActions': '{name} の操作',
  'dialog.cancel': 'キャンセル',
  'dialog.close': '閉じる',
  'language.label': '言語',
  'logo.label': 'ID プロバイダー',
  'meter.usage': '{used} / {limit}',
  'meter.unlimited': '{used}（上限なし）',
  'newPassword.label': '新しいパスワード',
  'newPassword.rules': '{min}〜{max}文字で入力してください。{recommended}文字以上を推奨します。ランダムな単語をいくつか並べると、長くて覚えやすいパスワードになります。よく使われるパスワードや、名前、メールアドレス、このサービスの名前を含むパスワードは使用できません。',
  'problem.rejected': 'うまくいきませんでした。入力内容を確認して、もう一度お試しください。',
  'problem.outdated': 'このページは古くなっています。続けるにはページを再読み込みしてください。',
  'problem.unreachable': 'サーバーに接続できませんでした。接続を確認して、もう一度お試しください。',
  'problem.unexpected': '問題が発生しました。もう一度お試しください。',
  'problem.throttled': { other: '試行回数が多すぎます。{count}秒後にもう一度お試しください。' },
  'problem.throttledWithoutWait': '試行回数が多すぎます。しばらく待ってから、もう一度お試しください。',
  'qrCode.label': '認証アプリ用のキーの QR コード',
  'recoveryCodes.advice': 'これらのリカバリーコードを安全な場所に保管してください。2 要素目の認証手段を失ったときに、各コードで 1 回サインインできます。コードが表示されるのは今回だけです。',
  'totpSetup.scan': '認証アプリでこのコードを読み取るか、キーを入力するか、このデバイスでリンクを開いてください。',
  'totpSetup.key': 'キー',
  'totpSetup.openApp': '認証アプリで開く',
  'update.availableNextStep': '新しいバージョンがあります。次のステップに進むと読み込まれます。',
  'update.availableNextPage': '新しいバージョンがあります。次のページに移動すると読み込まれます。',
  'update.reload': '再読み込み',
}
