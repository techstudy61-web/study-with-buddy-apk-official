const { app, BrowserWindow, ipcMain, shell } = require('electron');
const path = require('path');

const APP_URL = 'https://study-with-buddy-6cj.pages.dev/';
const UA_TAG = 'SWB_NATIVE_EXE/1.0';

let mainWin = null;
let overlayWin = null;

function createMainWindow() {
  mainWin = new BrowserWindow({
    width: 1280,
    height: 820,
    minWidth: 800,
    minHeight: 600,
    title: 'Study With Buddy',
    backgroundColor: '#020617',
    autoHideMenuBar: true,
    webPreferences: {
      preload: path.join(__dirname, 'preload.js'),
      contextIsolation: true,
      nodeIntegration: false,
      sandbox: true,
    },
  });

  const currentUa = mainWin.webContents.getUserAgent();
  mainWin.webContents.setUserAgent(`${currentUa} ${UA_TAG}`);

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
  body { background: transparent; overflow: hidden; font-family: system-ui, -apple-system, sans-serif; }
  .pill {
    display: flex; align-items: center; gap: 8px;
    height: 54px; padding: 0 12px; border-radius: 16px;
    background: rgba(2, 6, 23, 0.92);
    border: 2px solid #22D3EE;
    color: #fff;
    -webkit-app-region: drag;
  }
  .dot { width: 9px; height: 9px; border-radius: 99px; background: #10B981; flex-shrink: 0; }
  .text { flex: 1; min-width: 0; }
  .label { font-size: 10px; color: #94A3B8; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
  .clock { font-size: 17px; font-weight: 800; font-family: ui-monospace, monospace; color: #22D3EE; line-height: 1.1; }
  .close {
    -webkit-app-region: no-drag; cursor: pointer; border: none; background: transparent;
    color: #CBD5E1; font-size: 14px; padding: 4px;
  }
  .close:hover { color: #FB7185; }
</style>
</head>
<body>
  <div class="pill" id="pill">
    <div class="dot" id="dot"></div>
    <div class="text">
      <div class="label" id="lbl">Focus</div>
      <div class="clock" id="clk">25:00</div>
    </div>
    <button class="close" onclick="window.close()">&#x2715;</button>
  </div>
</body>
</html>`;
}

function showOrUpdateOverlay(data) {
  if (!overlayWin || overlayWin.isDestroyed()) {
    overlayWin = new BrowserWindow({
      width: 196,
      height: 58,
      x: 40,
      y: 40,
      frame: false,
      transparent: true,
      alwaysOnTop: true,
      skipTaskbar: true,
      resizable: false,
      hasShadow: true,
      webPreferences: {
        contextIsolation: true,
        nodeIntegration: false,
      },
    });
    overlayWin.setAlwaysOnTop(true, 'floating');
    overlayWin.loadURL('data:text/html;charset=utf-8,' + encodeURIComponent(buildOverlayHtml()));
    overlayWin.on('closed', () => {
      overlayWin = null;
    });
    overlayWin.webContents.once('did-finish-load', () => {
      pushOverlayData(data);
    });
  } else {
    pushOverlayData(data);
  }
}

function pushOverlayData(data) {
  if (!overlayWin || overlayWin.isDestroyed()) return;
  const safeTime = JSON.stringify(String(data.timeText || '25:00'));
  const safeLabel = JSON.stringify(String(data.label || 'Focus'));
  const safeAccent = JSON.stringify(String(data.accent || '#22D3EE'));
  const safeRunning = Boolean(data.isRunning);
  const js = `
    (function() {
      var clk = document.getElementById('clk');
      var lbl = document.getElementById('lbl');
      var dot = document.getElementById('dot');
      var pill = document.getElementById('pill');
      if (clk) { clk.textContent = ${safeTime}; clk.style.color = ${safeAccent}; }
      if (lbl) { lbl.textContent = ${safeLabel}; }
      if (dot) { dot.style.background = ${safeRunning ? "'#10B981'" : "'#F59E0B'"}; }
      if (pill) { pill.style.borderColor = ${safeAccent}; }
    })();
  `;
  overlayWin.webContents.executeJavaScript(js).catch(() => {});
}

ipcMain.on('swb-overlay-show', (_event, payload) => {
  showOrUpdateOverlay(payload || {});
});

ipcMain.on('swb-overlay-hide', () => {
  if (overlayWin && !overlayWin.isDestroyed()) {
    overlayWin.close();
  }
  overlayWin = null;
});

app.whenReady().then(() => {
  createMainWindow();
  app.on('activate', () => {
    if (BrowserWindow.getAllWindows().length === 0) createMainWindow();
  });
});

app.on('window-all-closed', () => {
  if (process.platform !== 'darwin') app.quit();
});
