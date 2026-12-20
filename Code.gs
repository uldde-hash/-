/**
 * 은행 알림 → 비공개 Google Drive 기록용 Google Apps Script 웹 앱
 * =============================================================
 * 안드로이드 앱(bank-notifier/android-app) 또는 Tasker 프로파일이 보내는 JSON을 받아서
 *  1) 내 Google Drive의 지정 폴더(기본: "은행입출금알림") 안에 있는 Google 스프레드시트에 한 행씩 추가
 *  2) 같은 폴더에 월별 CSV(bank_log_YYYY-MM.csv)와 월별 JSONL(bank_log_YYYY-MM.jsonl) 로그도 append
 *
 * 받는 JSON 예시 (앱/Tasker 공통):
 * {
 *   "app": "기업은행",
 *   "title": "IBK기업은행",
 *   "text": "10,000원이 입금되었습니다.",
 *   "timestamp": 1797726615000,          // epoch 초/밀리초 또는 ISO 날짜 문자열
 *   "secret": "내가_정한_토큰",           // SECRET을 설정한 경우 필수
 *   "source": "android-app",             // android-app | tasker (선택)
 *   "package": "com.ibk.android.ionebank" // 선택
 * }
 *
 * ─────────────────────────────────────────────────────────────
 * 3분 배포 절차 (자세한 설명은 상위 README.md 참고)
 *  1. https://script.google.com → 새 프로젝트 → 이 파일(Code.gs) 내용을 전부 붙여 넣기
 *  2. 아래 SECRET 을 원하는 토큰으로 바꾸기 (권장: 길고 예측 불가능한 문자열)
 *  3. 편집기에서 setup 함수를 한 번 실행하고 Google 계정 권한 승인
 *  4. [배포] → [새 배포] → 유형: 웹 앱
 *       - 실행 계정: 나
 *       - 액세스 권한: 모든 사용자 (Anyone)  ← 폰에서 로그인 없이 POST 하려면 필요
 *  5. 배포 후 나온 웹 앱 URL(https://script.google.com/macros/s/.../exec)을
 *     안드로이드 앱의 '웹훅 URL' 칸 또는 Tasker HTTP Request의 URL 칸에 붙여 넣기
 *  6. 앱의 [테스트 전송]을 눌러 Google Drive 시트에 테스트 행이 추가되는지 확인
 * ─────────────────────────────────────────────────────────────
 */

// ===================== 사용자 설정 =====================

/**
 * 보안 토큰(secret). 비워 두면 토큰 검사를 하지 않습니다. 비워 두지 않는 것을 강력히 권장합니다.
 * 예: 'bank-7f3a9c1e5b2d4f60a8c9e1d2b3a4c5d6'
 * 설정하면 앱/Tasker도 같은 값을 보내야만 기록됩니다.
 */
const SECRET = '';

/** 앱/Tasker가 보낸 비밀번호를 읽을 위치 (JSON 본문 필드 / HTTP 헤더 / 쿼리 파라미터) */
const SECRET_JSON_FIELD = 'secret';
const SECRET_HEADER = 'X-Bank-Secret';
const SECRET_QUERY_PARAM = 'secret';

/** 내 Google Drive 최상위에 만들 폴더 이름 */
const FOLDER_NAME = '은행입출금알림';
/** 위 폴더 안에 만들 구글 스프레드시트 이름과 시트(탭) 이름 */
const SPREADSHEET_NAME = '은행입출금알림_기록';
const SHEET_NAME = '기록';
/** 시간대 (한국 표준시) */
const TIMEZONE = 'Asia/Seoul';
/** 월별 파일 로그를 Drive에 남길지 여부 */
const WRITE_MONTHLY_CSV = true;
const WRITE_MONTHLY_JSONL = true;

/** 스프레드시트 첫 행(헤더) */
const HEADER_ROW = [
  '시각(알림)',
  '앱',
  '제목',
  '내용',
  '금액(원)',
  '구분',
  '패키지',
  '출처',
  '수신 시각',
  '원본 데이터'
];

// ===================== 웹 요청 진입점 =====================

/**
 * 브라우저에서 웹 앱 URL을 열었을 때 동작 상태를 보여 줍니다.
 */
function doGet(e) {
  return jsonOutput_({
    ok: true,
    service: 'bank-notifier-google-drive-webhook',
    message: '정상 동작 중입니다. 이 주소를 은행 알림 앱 또는 Tasker의 웹훅 URL로 넣으세요.',
    secretRequired: SECRET.length > 0,
    folder: FOLDER_NAME,
    spreadsheet: SPREADSHEET_NAME,
    sheet: SHEET_NAME,
    time: Utilities.formatDate(new Date(), TIMEZONE, 'yyyy-MM-dd HH:mm:ss')
  });
}

/**
 * 안드로이드 앱 / Tasker가 POST 로 보낸 JSON을 받아 처리합니다.
 */
function doPost(e) {
  try {
    var body = parseRequestBody_(e);

    if (!checkSecret_(e, body)) {
      return jsonOutput_({
        ok: false,
        error: 'unauthorized',
        message: '보안 토큰(secret)이 일치하지 않습니다.'
      });
    }

    var record = normalizeRecord_(body);
    if (!record.title && !record.text) {
      return jsonOutput_({
        ok: false,
        error: 'empty',
        message: 'title 또는 text가 비어 있어 기록하지 않았습니다.'
      });
    }

    var lock = LockService.getScriptLock();
    lock.waitLock(25000);
    try {
      var ctx = ensureSetup_();

      appendToSheet_(ctx.sheet, record);

      var monthly = [];
      if (WRITE_MONTHLY_CSV) {
        appendMonthlyCsv_(ctx.folder, record);
        monthly.push('csv');
      }
      if (WRITE_MONTHLY_JSONL) {
        appendMonthlyJsonl_(ctx.folder, record);
        monthly.push('jsonl');
      }

      return jsonOutput_({
        ok: true,
        message: '기록 완료',
        sheet: SPREADSHEET_NAME + ' / ' + SHEET_NAME,
        row: ctx.sheet.getLastRow(),
        monthly: monthly,
        time: record.timeText,
        app: record.app
      });
    } finally {
      lock.releaseLock();
    }
  } catch (err) {
    return jsonOutput_({
      ok: false,
      error: 'server_error',
      message: String(err && err.message ? err.message : err)
    });
  }
}

// ===================== 편집기에서 직접 실행하는 도우미 =====================

/**
 * 편집기에서 이 함수를 한 번 실행하면
 *  - Google Drive 접근 권한 승인 창이 뜨고
 *  - 폴더와 스프레드시트(헤더 포함)가 미리 만들어집니다.
 * 반환값에서 folderUrl / spreadsheetUrl 을 확인하세요.
 */
function setup() {
  var ctx = ensureSetup_();
  var result = {
    ok: true,
    secretRequired: SECRET.length > 0,
    folderName: FOLDER_NAME,
    folderId: ctx.folder.getId(),
    folderUrl: ctx.folder.getUrl(),
    spreadsheetId: ctx.spreadsheet.getId(),
    spreadsheetUrl: ctx.spreadsheet.getUrl(),
    sheet: SHEET_NAME,
    timezone: TIMEZONE
  };
  Logger.log(JSON.stringify(result, null, 2));
  return result;
}

/**
 * 편집기에서 doPost를 가짜 요청으로 한 번 실행해 보고 싶을 때 사용합니다.
 * (실제로 시트에 '테스트' 행이 하나 추가됩니다.)
 */
function testPost() {
  var fakeEvent = {
    postData: {
      contents: JSON.stringify({
        source: 'apps-script-test',
        test: true,
        app: '테스트',
        title: '연결 테스트 (스크립트 편집기)',
        text: '10,000원이 입금되었습니다. (테스트)',
        timestamp: Date.now(),
        secret: SECRET
      })
    },
    parameter: {},
    headers: {}
  };
  var out = doPost(fakeEvent);
  Logger.log(out.getContent());
  return out.getContent();
}

// ===================== 내부 구현 =====================

/** JSON 응답(ContentService) 반환 */
function jsonOutput_(obj) {
  return ContentService
    .createTextOutput(JSON.stringify(obj))
    .setMimeType(ContentService.MimeType.JSON);
}

/** 요청 본문 파싱: JSON 우선, 실패 시 form-urlencoded, 마지막으로 쿼리 파라미터 */
function parseRequestBody_(e) {
  if (e && e.postData && e.postData.contents) {
    var raw = e.postData.contents;
    try {
      var parsed = JSON.parse(raw);
      if (parsed && typeof parsed === 'object') {
        return parsed;
      }
    } catch (err) {
      // JSON이 아니면 아래에서 form 형식으로 시도
    }
    try {
      var params = {};
      var pairs = raw.split('&');
      for (var i = 0; i < pairs.length; i++) {
        var pair = pairs[i];
        var idx = pair.indexOf('=');
        if (idx > 0) {
          var key = decodeURIComponent(pair.substring(0, idx).replace(/\+/g, ' '));
          var value = decodeURIComponent(pair.substring(idx + 1).replace(/\+/g, ' '));
          params[key] = value;
        }
      }
      if (Object.keys(params).length > 0) {
        return params;
      }
    } catch (err2) {
      // 무시하고 아래로
    }
  }
  return (e && e.parameter) ? e.parameter : {};
}

/** 보안 토큰 확인 (SECRET이 비어 있으면 항상 통과) */
function checkSecret_(e, body) {
  if (!SECRET) return true;

  var candidate = '';

  if (body && body[SECRET_JSON_FIELD] !== undefined && body[SECRET_JSON_FIELD] !== null) {
    candidate = String(body[SECRET_JSON_FIELD]);
  }
  if (!candidate && e && e.parameter && e.parameter[SECRET_QUERY_PARAM]) {
    candidate = String(e.parameter[SECRET_QUERY_PARAM]);
  }
  if (!candidate && e && e.headers) {
    var headerKeys = Object.keys(e.headers);
    for (var i = 0; i < headerKeys.length; i++) {
      if (headerKeys[i].toLowerCase() === SECRET_HEADER.toLowerCase()) {
        candidate = String(e.headers[headerKeys[i]]);
        break;
      }
    }
  }
  return timingSafeEquals_(candidate, String(SECRET));
}

/** 길이가 같을 때 모든 문자를 비교해 타이밍 차이를 줄입니다. */
function timingSafeEquals_(a, b) {
  if (a.length !== b.length) return false;
  var diff = 0;
  for (var i = 0; i < a.length; i++) {
    diff |= a.charCodeAt(i) ^ b.charCodeAt(i);
  }
  return diff === 0;
}

/** Drive 폴더/스프레드시트/시트를 (없으면 만들어서) 준비하고 Script Properties에 ID를 저장 */
function ensureSetup_() {
  var props = PropertiesService.getScriptProperties();

  var folder = null;
  var folderId = props.getProperty('FOLDER_ID');
  if (folderId) {
    try {
      folder = DriveApp.getFolderById(folderId);
    } catch (err) {
      folder = null;
    }
  }
  if (!folder) {
    folder = getOrCreateFolder_(FOLDER_NAME);
    props.setProperty('FOLDER_ID', folder.getId());
  }

  var spreadsheet = null;
  var spreadsheetId = props.getProperty('SPREADSHEET_ID');
  if (spreadsheetId) {
    try {
      spreadsheet = SpreadsheetApp.openById(spreadsheetId);
    } catch (err2) {
      spreadsheet = null;
    }
  }
  if (!spreadsheet) {
    spreadsheet = getOrCreateSpreadsheet_(folder);
    props.setProperty('SPREADSHEET_ID', spreadsheet.getId());
  }

  var sheet = spreadsheet.getSheetByName(SHEET_NAME);
  if (!sheet) {
    sheet = spreadsheet.insertSheet(SHEET_NAME);
  }
  if (sheet.getLastRow() === 0) {
    sheet.appendRow(HEADER_ROW);
    sheet.setFrozenRows(1);
    sheet.getRange(1, 1, 1, HEADER_ROW.length).setFontWeight('bold');
    sheet.getRange('E2:E').setNumberFormat('#,##0');
    // 기본으로 생기는 'Sheet1'이 비어 있으면 정리
    var sheets = spreadsheet.getSheets();
    for (var i = 0; i < sheets.length; i++) {
      var s = sheets[i];
      if (s.getSheetId() !== sheet.getSheetId() && s.getLastRow() === 0 && sheets.length > 1) {
        spreadsheet.deleteSheet(s);
        break;
      }
    }
  }

  return { folder: folder, spreadsheet: spreadsheet, sheet: sheet };
}

function getOrCreateFolder_(name) {
  var it = DriveApp.getFoldersByName(name);
  if (it.hasNext()) return it.next();
  return DriveApp.createFolder(name);
}

function getOrCreateSpreadsheet_(folder) {
  var it = folder.getFilesByName(SPREADSHEET_NAME);
  while (it.hasNext()) {
    var f = it.next();
    if (f.getMimeType() === MimeType.GOOGLE_SHEETS) {
      return SpreadsheetApp.open(f);
    }
  }
  var ss = SpreadsheetApp.create(SPREADSHEET_NAME);
  DriveApp.getFileById(ss.getId()).moveTo(folder);
  var first = ss.getSheets()[0];
  if (first.getName() !== SHEET_NAME) {
    first.setName(SHEET_NAME);
  }
  return ss;
}

/** 받은 JSON을 시트/로그용 레코드로 정리 */
function normalizeRecord_(body) {
  var b = body || {};
  var receivedAt = new Date();

  var eventDate = parseEventDate_(b, receivedAt);

  var app = firstNonEmpty_([
    b.app, b.appName, b.package, b.packageName
  ], '알 수 없는 앱');

  var title = firstNonEmpty_([b.title, b.subject], '');
  var text = firstNonEmpty_([b.text, b.bigText, b.textLines, b.message], '');

  var direction = firstNonEmpty_([b.direction], '');
  if (!direction) direction = detectDirection_(title + ' ' + text);
  if (direction && b.test === true) direction = '테스트';

  var amount = null;
  if (b.amount !== undefined && b.amount !== null && String(b.amount).trim() !== '') {
    var n = Number(String(b.amount).replace(/,/g, ''));
    if (!isNaN(n) && isFinite(n)) amount = n;
  }
  if (amount === null) amount = extractAmount_(title + ' ' + text);

  var isTest = (b.test === true || String(b.test) === 'true');

  return {
    timeText: Utilities.formatDate(eventDate, TIMEZONE, 'yyyy-MM-dd HH:mm:ss'),
    receivedText: Utilities.formatDate(receivedAt, TIMEZONE, 'yyyy-MM-dd HH:mm:ss'),
    monthKey: Utilities.formatDate(eventDate, TIMEZONE, 'yyyy-MM'),
    app: String(app),
    title: String(title),
    text: String(text),
    amount: amount,
    direction: String(direction || (isTest ? '테스트' : '')),
    packageName: String(firstNonEmpty_([b.package, b.packageName], '')),
    source: String(firstNonEmpty_([b.source], isTest ? 'test' : 'webhook')),
    raw: safeRawJson_(b)
  };
}

/** timestamp(초/밀리초 epoch 또는 날짜 문자열) 해석. 못 읽으면 수신 시각 사용 */
function parseEventDate_(b, fallback) {
  var raw = b.timestamp;
  if (raw === undefined || raw === null) raw = b.timestampMs;
  if (raw === undefined || raw === null) raw = b.time;
  if (raw === undefined || raw === null) return fallback;

  var s = String(raw).trim();
  if (!s) return fallback;

  var num = Number(s);
  if (!isNaN(num) && isFinite(num)) {
    // 10자리(초)면 ×1000, 13자리(밀리초)면 그대로
    var ms = Math.abs(num) < 100000000000 ? num * 1000 : num;
    var d = new Date(ms);
    if (!isNaN(d.getTime())) return d;
  }
  var parsed = new Date(s);
  if (!isNaN(parsed.getTime())) return parsed;
  return fallback;
}

function firstNonEmpty_(values, fallback) {
  for (var i = 0; i < values.length; i++) {
    var v = values[i];
    if (v !== undefined && v !== null) {
      var s = String(v).trim();
      if (s) return s;
    }
  }
  return fallback;
}

/** '입금', '출금', '결제', '승인', '이체' 중 먼저 나오는 것을 구분으로 사용 */
function detectDirection_(text) {
  var order = ['입금', '출금', '결제', '승인', '이체'];
  for (var i = 0; i < order.length; i++) {
    if (text.indexOf(order[i]) !== -1) return order[i];
  }
  return '';
}

/**
 * "10,000원", "10,000 원", "₩10,000" 같은 금액 추출.
 * "잔액 1,234,567원"처럼 잔액/잔여/한도가 앞에 붙은 숫자는 우선 건너뜁니다.
 */
function extractAmount_(text) {
  if (!text) return null;

  var wonRe = /([0-9][0-9,]{0,14})\s*원/g;
  var all = [];
  var m;
  while ((m = wonRe.exec(text)) !== null) {
    var prefix = text.substring(Math.max(0, m.index - 8), m.index);
    var ignored = prefix.indexOf('잔액') !== -1 ||
      prefix.indexOf('잔여') !== -1 ||
      prefix.indexOf('한도') !== -1;
    all.push({ value: m[1], ignored: ignored });
  }
  if (all.length > 0) {
    var usable = all.filter(function (x) { return !x.ignored; });
    var pick = usable.length > 0 ? usable[0] : all[0];
    var n = Number(String(pick.value).replace(/,/g, ''));
    if (!isNaN(n) && n > 0) return n;
  }

  var symRe = /(?:₩|KRW)\s*([0-9][0-9,]{0,14})/;
  var sm = symRe.exec(text);
  if (sm) {
    var sn = Number(String(sm[1]).replace(/,/g, ''));
    if (!isNaN(sn) && sn > 0) return sn;
  }
  return null;
}

/** secret 필드는 빼고 원본 JSON을 문자열로 저장 */
function safeRawJson_(body) {
  try {
    var copy = {};
    var keys = Object.keys(body || {});
    for (var i = 0; i < keys.length; i++) {
      var k = keys[i];
      if (k.toLowerCase() === SECRET_JSON_FIELD.toLowerCase()) continue;
      copy[k] = body[k];
    }
    return JSON.stringify(copy);
  } catch (err) {
    return '';
  }
}

/** 스프레드시트에 한 행 추가 */
function appendToSheet_(sheet, r) {
  sheet.appendRow([
    r.timeText,
    r.app,
    r.title,
    r.text,
    r.amount !== null ? r.amount : '',
    r.direction,
    r.packageName,
    r.source,
    r.receivedText,
    r.raw
  ]);
}

/** 월별 CSV 파일(bank_log_YYYY-MM.csv)에 한 줄 append */
function appendMonthlyCsv_(folder, r) {
  var name = 'bank_log_' + r.monthKey + '.csv';
  var header = ['시각', '앱', '제목', '내용', '금액(원)', '구분', '패키지', '출처']
    .map(csvEscape_)
    .join(',');
  var line = [
    r.timeText,
    r.app,
    r.title,
    r.text,
    r.amount !== null ? String(r.amount) : '',
    r.direction,
    r.packageName,
    r.source
  ].map(csvEscape_).join(',');

  var existing = getOrCreateTextFile_(folder, name);
  var prefix = existing.content.length === 0 ? ('\uFEFF' + header + '\n') : '';
  existing.file.setContent(prefix + existing.content + line + '\n');
}

/** 월별 JSONL 파일(bank_log_YYYY-MM.jsonl)에 한 줄 append */
function appendMonthlyJsonl_(folder, r) {
  var name = 'bank_log_' + r.monthKey + '.jsonl';
  var obj = {
    time: r.timeText,
    app: r.app,
    title: r.title,
    text: r.text,
    amount: r.amount,
    direction: r.direction,
    package: r.packageName,
    source: r.source,
    raw: r.raw
  };
  var existing = getOrCreateTextFile_(folder, name);
  existing.file.setContent(existing.content + JSON.stringify(obj) + '\n');
}

function getOrCreateTextFile_(folder, name) {
  var it = folder.getFilesByName(name);
  if (it.hasNext()) {
    var f = it.next();
    return { file: f, content: f.getBlob().getDataAsString('UTF-8') };
  }
  var created = folder.createFile(name, '', MimeType.PLAIN_TEXT);
  return { file: created, content: '' };
}

function csvEscape_(value) {
  var s = (value === undefined || value === null) ? '' : String(value);
  if (s.indexOf(',') !== -1 || s.indexOf('"') !== -1 || s.indexOf('\n') !== -1 || s.indexOf('\r') !== -1) {
    return '"' + s.replace(/"/g, '""') + '"';
  }
  return s;
}
