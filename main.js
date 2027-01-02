const { app, BrowserWindow, ipcMain, screen, shell } = require('electron');
const path = require('path');

const APP_ID = 'com.asmdynamic.studywithbuddy.desktop';
const APP_URL = 'https://study-with-buddy-6cj.pages.dev/';
const UA_TAG = 'SWB_NATIVE_EXE/2.0';

// Ensure Three.js / WebGL 3D scenes stay hardware-accelerated on student laptops
app.commandLine.appendSwitch('ignore-gpu-blocklist');
app.commandLine.appendSwitch('enable-webgl');

if (process.platform === 'win32') {
  app.setAppUserModelId(APP_ID);
}

let mainWin = null;
let overlayWin = null;
let pendingOverlayPayload = null;

// Prevent duplicate desktop windows when clicking shortcut twice
const gotSingleInstanceLock = app.requestSingleInstanceLock();
if (!gotSingleInstanceLock) {
  app.quit();
} else {
  app.on('second-instance', () => {
    bringMainWindowToFront();
  });
}

function notifyMainOverlayState(isPinned, emitClosedEvent) {
  if (!mainWin || mainWin.isDestroyed()) return;
  try {
    mainWin.webContents.send('swb-overlay-state', Boolean(isPinned));
    if (emitClosedEvent) {
      mainWin.webContents
        .executeJavaScript("window.dispatchEvent(new CustomEvent('swb-native-overlay-closed'));")
        .catch(() => {});
    }
  } catch (_) {}
}

function dispatchCommandToMain(cmd) {
  if (!mainWin || mainWin.isDestroyed()) return;
  const safeCmd = JSON.stringify(String(cmd));
  mainWin.webContents
    .executeJavaScript(
      `window.dispatchEvent(new CustomEvent('swb-live-timer-cmd', { detail: ${safeCmd} }));`
    )
    .catch(() => {});
}

function bringMainWindowToFront() {
  if (!mainWin || mainWin.isDestroyed()) return;
  if (mainWin.isMinimized()) mainWin.restore();
  mainWin.show();
  mainWin.focus();
}

function buildOfflineFallbackHtml() {
  return `<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="utf-8" />
<title>Study With Buddy — Offline</title>
<style>
  * { box-sizing: border-box; margin: 0; padding: 0; }
  body {
    min-height: 100vh;
    display: flex;
    align-items: center;
    justify-content: center;
    background: radial-gradient(circle at top, #08202c 0%, #030712 72%);
    color: #f8fafc;
    font-family: "Segoe UI", system-ui, -apple-system, sans-serif;
    padding: 24px;
  }
  .box {
    max-width: 440px;
    width: 100%;
    text-align: center;
    padding: 32px 26px;
    border-radius: 22px;
    background: rgba(8, 19, 30, 0.9);
    border: 1px solid rgba(52, 211, 153, 0.35);
    box-shadow: 0 24px 60px rgba(0, 0, 0, 0.6);
  }
  .badge {
    display: inline-block;
    font-size: 11px;
    font-weight: 800;
    letter-spacing: 0.16em;
    text-transform: uppercase;
    color: #6ee7b7;
    background: rgba(16, 185, 129, 0.14);
    border: 1px solid rgba(52, 211, 153, 0.35);
    border-radius: 999px;
    padding: 4px 12px;
    margin-bottom: 16px;
  }
  h1 { font-size: 22px; font-weight: 800; margin-bottom: 8px; }
  p { font-size: 13px; color: #94a3b8; line-height: 1.55; margin-bottom: 22px; }
  button {
    cursor: pointer;
    border: none;
    border-radius: 12px;
    padding: 12px 22px;
    font-size: 13px;
    font-weight: 800;
    color: #041812;
    background: linear-gradient(90deg, #d4af37, #34d399);
    transition: transform 140ms ease, filter 140ms ease;
  }
  button:hover { filter: brightness(1.08); }
  button:active { transform: scale(0.97); }
</style>
</head>
<body>
  <div class="box">
    <div class="badge">ASM Dynamic Studio</div>
    <h1>No Internet Connection</h1>
    <p>Study With Buddy could not reach the cloud sanctuary right now. Check your Wi-Fi or hotspot and click retry.</p>
    <button onclick="window.location.href='${APP_URL}'">Retry Connection</button>
  </div>
</body>
</html>`;
}

function createMainWindow() {
  mainWin = new BrowserWindow({
    width: 1280,
    height: 820,
    minWidth: 800,
    minHeight: 600,
    title: 'Study With Buddy',
    backgroundColor: '#020617',
    autoHideMenuBar: true,
    show: false,
    webPreferences: {
      preload: path.join(__dirname, 'preload.js'),
      contextIsolation: true,
      nodeIntegration: false,
      sandbox: true,
    },
  });

  const currentUa = mainWin.webContents.getUserAgent();
  mainWin.webContents.setUserAgent(`${currentUa} ${UA_TAG}`);

  mainWin.once('ready-to-show', () => {
    if (mainWin && !mainWin.isDestroyed()) {
      mainWin.show();
    }
  });

  mainWin.webContents.on('did-fail-load', (_event, errorCode, _errorDesc, _validatedURL, isMainFrame) => {
    // Ignore aborted navigations (-3) and subframe loads
    if (!isMainFrame || errorCode === -3) return;
    if (!mainWin || mainWin.isDestroyed()) return;
    mainWin.loadURL('data:text/html;charset=utf-8,' + encodeURIComponent(buildOfflineFallbackHtml()));
    mainWin.show();
  });

  mainWin.webContents.setWindowOpenHandler(({ url }) => {
    try {
      const host = new URL(url).hostname.toLowerCase();
      const allowPopup =
        host.endsWith('pages.dev') ||
        host.endsWith('firebaseapp.com') ||
        host.endsWith('google.com') ||
        host.endsWith('googleapis.com') ||
        host.endsWith('gstatic.com');
      if (allowPopup) return { action: 'allow' };
    } catch (_) {}
    shell.openExternal(url);
    return { action: 'deny' };
  });

  mainWin.loadURL(APP_URL);

  mainWin.on('closed', () => {
    if (overlayWin && !overlayWin.isDestroyed()) {
      overlayWin.close();
    }
    overlayWin = null;
    mainWin = null;
  });
}

function buildOverlayHtml() {
  return `<!DOCTYPE html>
<html>
<head>
<meta charset="utf-8" />
<style>
  * { box-sizing: border-box; margin: 0; padding: 0; user-select: none; }
  html, body {
    width: 100%;
    height: 100%;
    background: transparent;
    overflow: hidden;
    font-family: "Segoe UI", system-ui, -apple-system, sans-serif;
  }
  .card {
    width: 248px;
    height: 102px;
    padding: 10px 12px;
    border-radius: 18px;
    background: linear-gradient(145deg, rgba(6, 17, 14, 0.95), rgba(10, 26, 21, 0.94));
    border: 1.5px solid #10B981;
    box-shadow: 0 12px 28px rgba(0, 0, 0, 0.48), inset 0 1px 0 rgba(255, 255, 255, 0.08);
    color: #F8FAFC;
    display: flex;
    flex-direction: column;
    justify-content: space-between;
    -webkit-app-region: drag;
  }
  .top {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 6px;
  }
  .title-wrap {
    display: flex;
    align-items: center;
    gap: 6px;
    min-width: 0;
    flex: 1;
  }
  .dot {
    width: 8px;
    height: 8px;
    border-radius: 999px;
    background: #10B981;
    box-shadow: 0 0 8px #10B981;
    flex-shrink: 0;
  }
  .label {
    font-size: 11px;
    font-weight: 700;
    color: #CBD5E1;
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }
  .badge {
    font-size: 9px;
    font-weight: 800;
    letter-spacing: 0.06em;
    text-transform: uppercase;
    padding: 2px 7px;
    border-radius: 999px;
    background: rgba(16, 185, 129, 0.18);
    border: 1px solid rgba(52, 211, 153, 0.4);
    color: #FEF08A;
    flex-shrink: 0;
  }
  .mid {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 8px;
    min-width: 0;
  }
  .display {
    min-width: 0;
    flex: 1;
  }
  .clock {
    font-size: 24px;
    font-weight: 800;
    font-variant-numeric: tabular-nums;
    font-family: ui-monospace, "Cascadia Mono", Consolas, monospace;
    color: #FFFFFF;
    line-height: 1.08;
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }
  .sub {
    font-size: 10px;
    color: #94A3B8;
    margin-top: 2px;
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
    display: none;
  }
  .btns {
    display: flex;
    align-items: center;
    gap: 4px;
    flex-shrink: 0;
    -webkit-app-region: no-drag;
  }
  button {
    -webkit-app-region: no-drag;
    cursor: pointer;
    border: 1px solid rgba(255, 255, 255, 0.14);
    background: rgba(255, 255, 255, 0.08);
    color: #E2E8F0;
    border-radius: 9px;
    font-size: 10.5px;
    font-weight: 700;
    padding: 5px 8px;
    transition: background 140ms ease, transform 120ms ease;
  }
  button:hover {
    background: rgba(255, 255, 255, 0.18);
  }
  button:active {
    transform: scale(0.95);
  }
  .btn-primary {
    background: #10B981;
    border-color: transparent;
    color: #041E16;
  }
  .btn-primary:hover {
    filter: brightness(1.08);
    background: #10B981;
  }
  .btn-close {
    padding: 5px 7px;
    color: #94A3B8;
  }
  .btn-close:hover {
    color: #FB7185;
    background: rgba(251, 113, 133, 0.16);
  }
  .track {
    width: 100%;
    height: 4px;
    border-radius: 999px;
    background: rgba(255, 255, 255, 0.12);
    overflow: hidden;
  }
  .fill {
    height: 100%;
    width: 12%;
    border-radius: 999px;
    background: #10B981;
    transition: width 350ms ease;
  }
</style>
</head>
<body>
  <div class="card" id="card">
    <div class="top">
      <div class="title-wrap">
        <div class="dot" id="dot"></div>
        <div class="label" id="lbl">Deep Focus</div>
      </div>
      <div class="badge" id="badge">LIVE</div>
    </div>
    <div class="mid">
      <div class="display">
        <div class="clock" id="clk">25:00</div>
        <div class="sub" id="sub"></div>
      </div>
      <div class="btns">
        <button class="btn-primary" id="btnToggle" title="Pause / Resume">Pause</button>
        <button id="btnOpen" title="Open Study With Buddy">&#8599;</button>
        <button class="btn-close" id="btnClose" title="Unpin Widget">&#x2715;</button>
      </div>
    </div>
    <div class="track" id="track">
      <div class="fill" id="fill"></div>
    </div>
  </div>
  <script>
    window.__swbState = {
      widgetKind: 'timer',
      subject: 'Deep Focus',
      accentHex: '#10B981',
      isRunning: true,
      strictMode: false,
      xpMultiplier: 1,
      mode: 'focus',
      endsAtMs: null,
      remainingSec: 1500,
      totalSec: 1500,
      timeText: '',
      noteText: '',
      secondaryText: '',
      streakDays: 1
    };

    function fmtClock(sec) {
      var s = Math.max(0, Math.floor(sec));
      var d = Math.floor(s / 86400);
      var h = Math.floor((s % 86400) / 3600);
      var m = Math.floor((s % 3600) / 60);
      var r = s % 60;
      if (d > 0) return d + 'd ' + String(h).padStart(2, '0') + 'h ' + String(m).padStart(2, '0') + 'm';
      if (h > 0) return String(h).padStart(2, '0') + ':' + String(m).padStart(2, '0') + ':' + String(r).padStart(2, '0');
      return String(m).padStart(2, '0') + ':' + String(r).padStart(2, '0');
    }

    function sendCmd(name) {
      window.location.hash = 'cmd=' + name + '&t=' + Date.now();
    }

    document.getElementById('btnToggle').addEventListener('click', function() {
      sendCmd('toggle_pause');
    });
    document.getElementById('btnOpen').addEventListener('click', function() {
      sendCmd('open_app');
    });
    document.getElementById('btnClose').addEventListener('click', function() {
      window.close();
    });

    function render() {
      var st = window.__swbState;
      var accent = st.accentHex || '#10B981';
      var card = document.getElementById('card');
      var dot = document.getElementById('dot');
      var lbl = document.getElementById('lbl');
      var badge = document.getElementById('badge');
      var clk = document.getElementById('clk');
      var sub = document.getElementById('sub');
      var btnToggle = document.getElementById('btnToggle');
      var track = document.getElementById('track');
      var fill = document.getElementById('fill');

      card.style.borderColor = accent;
      dot.style.background = st.isRunning || st.widgetKind === 'note' ? accent : '#F59E0B';
      dot.style.boxShadow = '0 0 8px ' + dot.style.background;
      lbl.textContent = st.subject || 'Deep Focus';

      var remSec = st.remainingSec;
      if (st.isRunning && typeof st.endsAtMs === 'number') {
        remSec = Math.max(0, Math.ceil((st.endsAtMs - Date.now()) / 1000));
      }
      var pct = st.totalSec > 0 ? Math.max(0, Math.min(100, ((st.totalSec - remSec) / st.totalSec) * 100)) : 0;

      if (st.widgetKind === 'note') {
        badge.textContent = 'NOTE';
        clk.style.fontSize = '13px';
        clk.style.fontFamily = 'inherit';
        clk.textContent = st.noteText || 'Stay focused!';
        sub.style.display = 'none';
        btnToggle.style.display = 'none';
        track.style.display = 'none';
      } else if (st.widgetKind === 'streak') {
        badge.textContent = 'STREAK';
        clk.style.fontSize = '20px';
        clk.style.fontFamily = 'ui-monospace, monospace';
        clk.textContent = (st.streakDays || 1) + 'd Streak';
        sub.style.display = st.secondaryText ? 'block' : 'none';
        sub.textContent = st.secondaryText || '';
        btnToggle.style.display = 'none';
        track.style.display = 'block';
      } else if (st.widgetKind === 'countdown') {
        badge.textContent = 'EXAM';
        clk.style.fontSize = '18px';
        clk.style.fontFamily = 'ui-monospace, monospace';
        clk.textContent = fmtClock(remSec);
        sub.style.display = st.secondaryText ? 'block' : 'none';
        sub.textContent = st.secondaryText || '';
        btnToggle.style.display = 'none';
        track.style.display = 'block';
      } else {
        badge.textContent = st.strictMode && st.mode === 'focus' && st.xpMultiplier >= 2
          ? '2x XP'
          : st.mode === 'break'
            ? 'BREAK'
            : st.isRunning
              ? 'LIVE'
              : 'PAUSED';
        clk.style.fontSize = '24px';
        clk.style.fontFamily = 'ui-monospace, monospace';
        clk.textContent = st.timeText ? st.timeText : fmtClock(remSec);
        sub.style.display = 'none';
        btnToggle.style.display = 'inline-block';
        btnToggle.style.background = accent;
        btnToggle.textContent = st.strictMode && st.isRunning ? 'Locked' : st.isRunning ? 'Pause' : 'Resume';
        track.style.display = 'block';
      }

      fill.style.width = Math.max(4, pct).toFixed(1) + '%';
      fill.style.background = accent;
    }

    window.__swbUpdate = function(next) {
      window.__swbState = Object.assign({}, window.__swbState, next || {});
      render();
    };

    render();
    setInterval(render, 1000);
  </script>
</body>
</html>`;
}

function pushOverlayData(data) {
  pendingOverlayPayload = data;
  if (!overlayWin || overlayWin.isDestroyed()) return;
  const serialized = JSON.stringify(data || {});
  overlayWin.webContents
    .executeJavaScript(`window.__swbUpdate && window.__swbUpdate(${serialized});`)
    .catch(() => {});
}

function showOrUpdateOverlay(data) {
  pendingOverlayPayload = data || {};
  if (!overlayWin || overlayWin.isDestroyed()) {
    let startX = 40;
    let startY = 40;
    try {
      const workArea = screen.getPrimaryDisplay().workArea;
      startX = Math.max(16, workArea.x + workArea.width - 272);
      startY = Math.max(16, workArea.y + 24);
    } catch (_) {}

    overlayWin = new BrowserWindow({
      width: 256,
      height: 110,
      x: startX,
      y: startY,
      frame: false,
      transparent: true,
      alwaysOnTop: true,
      skipTaskbar: true,
      resizable: false,
      hasShadow: false,
      webPreferences: {
        contextIsolation: true,
        nodeIntegration: false,
        sandbox: true,
      },
    });

    overlayWin.setAlwaysOnTop(true, 'screen-saver');
    try {
      overlayWin.setVisibleOnAllWorkspaces(true, { visibleOnFullScreen: true });
    } catch (_) {}

    overlayWin.loadURL('data:text/html;charset=utf-8,' + encodeURIComponent(buildOverlayHtml()));

    overlayWin.webContents.on('did-navigate-in-page', (_event, url) => {
      const hashIdx = url.indexOf('#');
      if (hashIdx === -1) return;
      const hash = url.slice(hashIdx + 1);
      if (hash.startsWith('cmd=toggle_pause')) {
        dispatchCommandToMain('toggle_pause');
      } else if (hash.startsWith('cmd=open_app')) {
        bringMainWindowToFront();
        dispatchCommandToMain('open_room');
      }
    });

    overlayWin.webContents.once('did-finish-load', () => {
      if (pendingOverlayPayload) {
        pushOverlayData(pendingOverlayPayload);
      }
    });

    overlayWin.on('closed', () => {
      overlayWin = null;
      notifyMainOverlayState(false, true);
    });

    notifyMainOverlayState(true, false);
  } else {
    pushOverlayData(pendingOverlayPayload);
    notifyMainOverlayState(true, false);
  }
}

ipcMain.on('swb-overlay-show', (_event, payload) => {
  showOrUpdateOverlay(payload || {});
});

ipcMain.on('swb-overlay-hide', () => {
  if (overlayWin && !overlayWin.isDestroyed()) {
    overlayWin.close();
  }
  overlayWin = null;
  notifyMainOverlayState(false, false);
});

app.whenReady().then(() => {
  if (!gotSingleInstanceLock) return;
  createMainWindow();
  app.on('activate', () => {
    if (BrowserWindow.getAllWindows().length === 0) createMainWindow();
  });
});

app.on('window-all-closed', () => {
  if (process.platform !== 'darwin') app.quit();
});
