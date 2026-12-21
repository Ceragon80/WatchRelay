const PROJECT = 'replace-project'
const FILE_ID = 'replace-file'

// Only a hint is sent. Never transmit Drive IDs, request IDs, tokens or health data.
function readName_() {
  if (PROJECT === 'replace-project' || FILE_ID === 'replace-file') throw Error('Заполните первые две строки')
  const file = DriveApp.getFileById(FILE_ID)
  if (file.isTrashed()) throw Error('Файл в корзине')
  const name = file.getName()
  if (!/^WR_Request_(idle|[0-9a-f]{32})\.txt$/.test(name)) throw Error('Выберите файл WR_Request_')
  return name
}
function ping_() {
  const response = UrlFetchApp.fetch('https://fcm.googleapis.com/v1/projects/' + encodeURIComponent(PROJECT) + '/messages:send', {
    method: 'post', contentType: 'application/json', muteHttpExceptions: true, followRedirects:false,
    headers: {Authorization:'Bearer ' + ScriptApp.getOAuthToken()},
    payload: JSON.stringify({message: {topic:'watchrelay_check_v1',data:{action:'check'},
      android:{priority:'normal',ttl:'180s',collapse_key:'watchrelay'}}})
  })
  const code = response.getResponseCode()
  if (code !== 200) throw Error('FCM HTTP ' + code + ' · проверьте проект, API и права отправителя')
}
function install() {
  const name = readName_()
  ping_()
  stop()
  PropertiesService.getUserProperties().setProperty('last',name)
  ScriptApp.newTrigger('tick').timeBased().everyMinutes(1).create()
}
function tick() {
  const lock=LockService.getUserLock()
  if(!lock.tryLock(1000))return
  try {
    const p=PropertiesService.getUserProperties()
    const name=readName_()
    if(name==='WR_Request_idle.txt'||name===p.getProperty('last'))return
    ping_()
    p.setProperty('last',name)
  } finally {lock.releaseLock()}
}
function stop() {
  ScriptApp.getProjectTriggers().filter(t=>t.getHandlerFunction()==='tick')
    .forEach(t=>ScriptApp.deleteTrigger(t))
}
