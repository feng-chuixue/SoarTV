// SoarTV 桌面端：一个 Tauri 外壳 + 一个随包分发的后端（裁剪过的 JRE + Spring Boot jar）。
//
// 启动顺序：
//   1) 先开一个本地「启动中」窗口（webui/splash.html）；
//   2) 挑一个空闲端口，拉起 resources/runtime/bin/java(.exe) -jar resources/app/soartv-backend.jar
//      （profile=local → 嵌入式 H2，数据目录由 Tauri 的 app_data_dir 决定）；
//   3) 端口通了以后，开主窗口指向 http://127.0.0.1:<port>，关掉启动窗口；
//   4) 退出时先请求 /api/desktop/quit 让 Spring 正常关停（H2 落盘、连接池收尾），
//      等不到再硬杀 —— Windows 上没有 SIGTERM，硬杀会跳过关闭钩子，所以这一步是必须的。
#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

use std::io::{Read, Write};
use std::net::{SocketAddr, TcpListener, TcpStream};
use std::path::{Path, PathBuf};
use std::process::{Child, Command};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

use tauri::{Manager, RunEvent, WebviewUrl, WebviewWindowBuilder};

#[cfg(windows)]
use std::os::windows::process::CommandExt;

const SPLASH: &str = "splash";
const MAIN: &str = "main";
const START_TIMEOUT: Duration = Duration::from_secs(120);
/// 子进程不弹控制台窗口（Windows 上 java.exe 默认会带一个黑框）
#[cfg(windows)]
const CREATE_NO_WINDOW: u32 = 0x0800_0000;

struct Backend {
    child: Child,
    port: u16,
    token: String,
}

fn main() {
    let backend: Arc<Mutex<Option<Backend>>> = Arc::new(Mutex::new(None));
    let backend_for_setup = Arc::clone(&backend);

    // macOS 上 Tauri 默认会装一整套 AppKit 菜单，其中 Edit 里的
    // Undo/Redo/Cut/Copy/Paste/Select All 绑定着 ⌘Z / ⇧⌘Z / ⌘X / ⌘C / ⌘V / ⌘A，
    // 这些原生菜单项会在 responder chain 上先把按键吃掉，WKWebView 里的
    // keydown 根本收不到 —— 画布的撤销、复制粘贴、全选因此全部失效。
    //
    // 但反过来，把 Edit 整个去掉，输入框里的文本复制粘贴又失去系统响应者。
    // 所以菜单按焦点切换：默认（画布）不含 Edit，输入框聚焦时由前端调
    // set_edit_menu_mode 装上 Edit，失焦再卸掉。
    let builder = tauri::Builder::default().invoke_handler(tauri::generate_handler![set_edit_menu_mode]);
    #[cfg(target_os = "macos")]
    let builder = builder.menu(|handle| macos_menu(handle, false));

    let app = builder
        .setup(move |app| {
            // 启动窗口：切到主窗口之前让用户看到「正在启动本地服务」
            let splash = WebviewWindowBuilder::new(app, SPLASH, WebviewUrl::App("splash.html".into()))
                .title("SoarTV")
                .inner_size(460.0, 320.0)
                .resizable(false)
                .center()
                .decorations(false)
                .build()?;

            let data_dir = app.path().app_data_dir()?;
            std::fs::create_dir_all(&data_dir)?;

            let resources = app.path().resource_dir()?;
            let java = locate(&resources, java_binary());
            let jar = locate(&resources, "app/soartv-backend.jar");
            // 随包再放一份前端产物：后端自己托管页面，局域网里的同事用浏览器就能进来
            let webui = locate(&resources, "webui");
            if !java.exists() || !jar.exists() {
                let msg = format!("缺少运行文件：{} / {}", java.display(), jar.display());
                let _ = splash.eval(&format!("window.bootError && window.bootError({msg:?})"));
                return Ok(());
            }

            let port = free_port();
            // 退出接口的令牌：每次启动随机生成，只存在于本机进程环境里
            let token = desktop_token();
            let mut command = Command::new(&java);
            command
                .arg("-XX:MaxRAMPercentage=50")
                .arg("-jar")
                .arg(&jar)
                .arg("--spring.profiles.active=local")
                .arg(format!("--server.port={port}"))
                .env("SOARTV_DATA_DIR", &data_dir)
                .env("SOARTV_DESKTOP_TOKEN", &token)
                .current_dir(&data_dir);
            if webui.exists() {
                // 用环境变量而不是 --app.ui.dir：Windows 上路径带空格时不用纠结引号
                command.env("UI_DIR", &webui);
            }
            #[cfg(windows)]
            command.creation_flags(CREATE_NO_WINDOW);

            match command.spawn() {
                Ok(child) => {
                    *backend_for_setup.lock().unwrap() = Some(Backend { child, port, token });
                }
                Err(err) => {
                    let msg = format!("本地服务启动失败：{err}");
                    let _ = splash.eval(&format!("window.bootError && window.bootError({msg:?})"));
                    return Ok(());
                }
            }

            // 菜单跟随输入焦点切换：前端把焦点状态写进本地后端，这里轮询。
            #[cfg(target_os = "macos")]
            spawn_edit_menu_poller(app.handle().clone(), port);

            let handle = app.handle().clone();
            std::thread::spawn(move || {
                let ready = wait_until_ready(port, START_TIMEOUT);
                let h = handle.clone();
                let _ = handle.run_on_main_thread(move || {
                    if let Some(splash) = h.get_webview_window(SPLASH) {
                        let _ = splash.close();
                    }
                    if !ready {
                        return;
                    }
                    // 主窗口直接指向本机后端：页面、REST、/ws 协同同源，和浏览器访问完全一致
                    let url = match format!("http://127.0.0.1:{port}").parse::<tauri::Url>() {
                        Ok(url) => url,
                        Err(_) => return,
                    };
                    let _ = WebviewWindowBuilder::new(&h, MAIN, WebviewUrl::External(url))
                        .title("SoarTV")
                        .inner_size(1440.0, 900.0)
                        .min_inner_size(1100.0, 680.0)
                        .build();
                });
            });
            Ok(())
        })
        .build(tauri::generate_context!())
        .expect("Tauri 初始化失败");

    app.run(move |_app, event| {
        if let RunEvent::Exit = event {
            if let Some(backend) = backend.lock().unwrap().take() {
                stop_backend(backend);
            }
        }
    });
}

/// macOS 菜单：App / File / [Edit] / View / Window。
///
/// `with_edit` 控制是否装 Edit 子菜单：
/// - 画布聚焦时 false：不装 Edit，⌘Z/⌘C/⌘V/⌘A 不会被菜单抢占，网页 keydown 能收到；
/// - 输入框聚焦时 true：装 Edit，系统 copy:/paste: 有承载，文本复制粘贴正常。
/// 由前端按焦点调用 `set_edit_menu_mode` 切换。
#[cfg(target_os = "macos")]
fn macos_menu<R: tauri::Runtime>(
    app: &tauri::AppHandle<R>,
    with_edit: bool,
) -> tauri::Result<tauri::menu::Menu<R>> {
    use tauri::menu::{AboutMetadata, Menu, PredefinedMenuItem, Submenu};

    let info = app.package_info();
    let name = info.name.clone();
    let about = AboutMetadata {
        name: Some(name.clone()),
        version: Some(info.version.to_string()),
        ..Default::default()
    };

    let app_menu = Submenu::with_items(
        app,
        name,
        true,
        &[
            &PredefinedMenuItem::about(app, None, Some(about))?,
            &PredefinedMenuItem::separator(app)?,
            &PredefinedMenuItem::services(app, None)?,
            &PredefinedMenuItem::separator(app)?,
            &PredefinedMenuItem::hide(app, None)?,
            &PredefinedMenuItem::hide_others(app, None)?,
            &PredefinedMenuItem::separator(app)?,
            &PredefinedMenuItem::quit(app, None)?,
        ],
    )?;
    let file_menu = Submenu::with_items(
        app,
        "File",
        true,
        &[&PredefinedMenuItem::close_window(app, None)?],
    )?;
    let edit_menu = if with_edit {
        Some(Submenu::with_items(
            app,
            "Edit",
            true,
            &[
                &PredefinedMenuItem::undo(app, None)?,
                &PredefinedMenuItem::redo(app, None)?,
                &PredefinedMenuItem::separator(app)?,
                &PredefinedMenuItem::cut(app, None)?,
                &PredefinedMenuItem::copy(app, None)?,
                &PredefinedMenuItem::paste(app, None)?,
                &PredefinedMenuItem::select_all(app, None)?,
            ],
        )?)
    } else {
        None
    };
    let view_menu = Submenu::with_items(
        app,
        "View",
        true,
        &[&PredefinedMenuItem::fullscreen(app, None)?],
    )?;
    let window_menu = Submenu::with_items(
        app,
        "Window",
        true,
        &[
            &PredefinedMenuItem::minimize(app, None)?,
            &PredefinedMenuItem::maximize(app, None)?,
            &PredefinedMenuItem::separator(app)?,
            &PredefinedMenuItem::close_window(app, None)?,
        ],
    )?;

    match &edit_menu {
        Some(edit) => Menu::with_items(app, &[&app_menu, &file_menu, edit, &view_menu, &window_menu]),
        None => Menu::with_items(app, &[&app_menu, &file_menu, &view_menu, &window_menu]),
    }
}

/// 按焦点切换 macOS 编辑菜单（见 `macos_menu`）。
///
/// mode = "text"：装上 Edit，输入框里的系统复制/粘贴/撤销/全选可用；
/// mode = "canvas"：卸掉 Edit，⌘C / ⌘V 等留给网页 keydown（画布节点复制粘贴）。
/// 非 macOS 没有菜单栏这一层，直接忽略。
#[tauri::command]
fn set_edit_menu_mode(app: tauri::AppHandle, mode: String) {
    // 诊断用：确认前端的 IPC 到底有没有打到命令里（排查完可以删）
    append_menu_log(&format!("invoke mode={mode}"));
    #[cfg(target_os = "macos")]
    {
        match macos_menu(&app, mode == "text") {
            Ok(menu) => {
                let _ = app.set_menu(menu);
                append_menu_log("menu applied");
            }
            Err(err) => append_menu_log(&format!("menu build failed: {err}")),
        }
    }
    #[cfg(not(target_os = "macos"))]
    {
        let _ = (app, mode);
    }
}

/// 把菜单切换过程追加写到 /tmp/soartv-edit-menu.log，排查 IPC / 菜单问题用。
fn append_menu_log(line: &str) {
    use std::io::Write;
    let stamp = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_millis())
        .unwrap_or(0);
    let _ = std::fs::OpenOptions::new()
        .create(true)
        .append(true)
        .open("/tmp/soartv-edit-menu.log")
        .and_then(|mut file| writeln!(file, "{stamp} {line}"));
}

/// 菜单跟随输入焦点切换。
///
/// 桌面端窗口加载的是后端托管的 `http://127.0.0.1:端口` 页面，Tauri 的 IPC 脚本不会
/// 注入到这种远程页面，前端调不到外壳命令。所以改由前端把「焦点是否在输入框」写进
/// 本地后端（POST /api/desktop/edit-menu-focus），这里轮询它：状态一变就在主线程重建
/// 菜单 —— 输入框聚焦时装 Edit（系统复制粘贴可用），回到画布时卸掉（⌘C/⌘V 留给网页）。
#[cfg(target_os = "macos")]
fn spawn_edit_menu_poller(app: tauri::AppHandle, port: u16) {
    std::thread::spawn(move || {
        let mut last: Option<bool> = None;
        loop {
            std::thread::sleep(Duration::from_millis(120));
            let Some(editing) = fetch_edit_focus(port) else {
                continue;
            };
            if last == Some(editing) {
                continue;
            }
            last = Some(editing);
            append_menu_log(&format!("menu switch editing={editing}"));
            let handle = app.clone();
            let _ = app.run_on_main_thread(move || {
                if let Ok(menu) = macos_menu(&handle, editing) {
                    let _ = handle.set_menu(menu);
                }
            });
        }
    });
}

/// 很短的 HTTP GET：只读 /api/desktop/edit-menu-focus 的 `{"data":true|false}`。
/// 后端还没起来时连不上，返回 None，下一轮再试。
#[cfg(target_os = "macos")]
fn fetch_edit_focus(port: u16) -> Option<bool> {
    let mut stream = TcpStream::connect(("127.0.0.1", port)).ok()?;
    stream.set_read_timeout(Some(Duration::from_millis(250))).ok()?;
    stream.set_write_timeout(Some(Duration::from_millis(250))).ok()?;
    write!(
        stream,
        "GET /api/desktop/edit-menu-focus HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n"
    )
    .ok()?;
    let mut response = String::new();
    stream.read_to_string(&mut response).ok()?;
    let body = response.split("\r\n\r\n").nth(1)?;
    if body.contains("\"data\":true") {
        Some(true)
    } else if body.contains("\"data\":false") {
        Some(false)
    } else {
        None
    }
}

fn java_binary() -> &'static str {
    if cfg!(windows) {
        "runtime/bin/java.exe"
    } else {
        "runtime/bin/java"
    }
}

/// 打包后资源在 Contents/Resources/<path>（Windows 下是 <安装目录>/resources/<path>）；
/// `tauri dev` 时资源没被复制，退回源码目录。
fn locate(resources: &Path, relative: &str) -> PathBuf {
    let bundled = resources.join(relative);
    if bundled.exists() {
        return strip_verbatim(bundled);
    }
    PathBuf::from(env!("CARGO_MANIFEST_DIR")).join(relative)
}

/// Tauri 在 Windows 上给出的资源路径带 `\\?\` 前缀，java 的 `-jar` 不认这种 verbatim 路径
/// （会报“找不到主类”），传给子进程前统一去掉。
fn strip_verbatim(path: PathBuf) -> PathBuf {
    if cfg!(windows) {
        if let Some(s) = path.to_str() {
            if let Some(rest) = s.strip_prefix(r"\\?\") {
                return PathBuf::from(rest);
            }
        }
    }
    path
}

fn free_port() -> u16 {
    TcpListener::bind("127.0.0.1:0")
        .and_then(|listener| listener.local_addr())
        .map(|addr| addr.port())
        .unwrap_or(18080)
}

fn wait_until_ready(port: u16, timeout: Duration) -> bool {
    let started = Instant::now();
    while started.elapsed() < timeout {
        if TcpStream::connect(("127.0.0.1", port)).is_ok() {
            return true;
        }
        std::thread::sleep(Duration::from_millis(300));
    }
    false
}

fn desktop_token() -> String {
    let nanos = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_nanos())
        .unwrap_or(0);
    format!("{:x}{:x}{:x}", std::process::id(), nanos, nanos.rotate_left(23))
}

/// 先请后端自己关停（H2 落盘），等 12 秒还不退再硬杀。
/// 之所以不直接 kill：Windows 终止进程不等于给 JVM 发信号，关闭钩子不会跑，H2 可能留下未清理的日志。
fn stop_backend(mut backend: Backend) {
    let _ = quit_via_http(backend.port, &backend.token);
    let deadline = Instant::now() + Duration::from_secs(12);
    while Instant::now() < deadline {
        if let Ok(Some(_)) = backend.child.try_wait() {
            return;
        }
        std::thread::sleep(Duration::from_millis(200));
    }
    terminate(&mut backend.child);
}

/// 手写一个最小 HTTP 请求：只访问 127.0.0.1，没必要为此引入 HTTP 客户端依赖。
fn quit_via_http(port: u16, token: &str) -> bool {
    let addr = SocketAddr::from(([127, 0, 0, 1], port));
    let mut stream = match TcpStream::connect_timeout(&addr, Duration::from_millis(800)) {
        Ok(stream) => stream,
        Err(_) => return false,
    };
    let _ = stream.set_write_timeout(Some(Duration::from_millis(800)));
    let request = format!(
        "POST /api/desktop/quit HTTP/1.1\r\nHost: 127.0.0.1\r\nX-Desktop-Token: {token}\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
    );
    if stream.write_all(request.as_bytes()).is_err() {
        return false;
    }
    let mut buf = [0u8; 64];
    let _ = stream.read(&mut buf);
    true
}

#[cfg(unix)]
fn terminate(child: &mut Child) {
    let _ = Command::new("kill")
        .arg("-TERM")
        .arg(child.id().to_string())
        .status();
    for _ in 0..25 {
        if let Ok(Some(_)) = child.try_wait() {
            return;
        }
        std::thread::sleep(Duration::from_millis(200));
    }
    let _ = child.kill();
    let _ = child.wait();
}

#[cfg(not(unix))]
fn terminate(child: &mut Child) {
    let _ = child.kill();
    let _ = child.wait();
}
