//! Things Slint has no setting for, done with Windows itself:
//!
//! * window opacity (Options > General > Window opacity)
//! * every window opens in the middle of the screen; only the main window
//!   can be maximized (the others are resized from their edges)
//! * the progress of a download on its window's taskbar button
//! * dragging a finished file out of the list onto the desktop / a folder

use slint::ComponentHandle;
use std::cell::Cell;

thread_local! {
    // (window handle, percent) applied last
    static APPLIED: Cell<(isize, u32)> = const { Cell::new((0, 100)) };
}

/// The Win32 handle of a shown window (for the native menu).
#[cfg(windows)]
pub(crate) fn hwnd(w: &slint::Window) -> Option<isize> {
    hwnd_of(w)
}

/// The Win32 handle of a shown window.
#[cfg(windows)]
fn hwnd_of(w: &slint::Window) -> Option<isize> {
    use raw_window_handle::{HasWindowHandle, RawWindowHandle};
    let handle = w.window_handle();
    let wh = handle.window_handle().ok()?;
    match wh.as_raw() {
        RawWindowHandle::Win32(raw) => Some(raw.hwnd.get()),
        _ => None,
    }
}

/// Make `w` `pct` % solid (50..=100). Called again every second for the main
/// window: it does nothing when nothing changed.
pub(crate) fn set_opacity(w: &slint::Window, pct: u32) {
    let pct = pct.clamp(50, 100);
    #[cfg(windows)]
    {
        use windows_sys::Win32::UI::WindowsAndMessaging::{
            GetWindowLongPtrW, SetLayeredWindowAttributes, SetWindowLongPtrW, GWL_EXSTYLE, LWA_ALPHA, WS_EX_LAYERED,
        };
        let Some(id) = hwnd_of(w) else { return };
        let hwnd = id as windows_sys::Win32::Foundation::HWND;
        // SAFETY: hwnd is the live window of `w`; only its extended style and
        // its alpha are changed
        unsafe {
            let ex = GetWindowLongPtrW(hwnd, GWL_EXSTYLE);
            // a pointer-sized value: 32 bits in the 32-bit build (Windows 7)
            #[cfg(target_pointer_width = "64")]
            let bit = WS_EX_LAYERED as isize;
            #[cfg(not(target_pointer_width = "64"))]
            let bit = WS_EX_LAYERED as i32;
            let layered = ex & bit != 0;
            // the window may have got its style back from the toolkit
            if APPLIED.with(|a| a.get()) == (id, pct) && layered == (pct < 100) {
                return;
            }
            if pct >= 100 {
                if layered {
                    SetWindowLongPtrW(hwnd, GWL_EXSTYLE, ex & !bit);
                }
            } else {
                if !layered {
                    SetWindowLongPtrW(hwnd, GWL_EXSTYLE, ex | bit);
                }
                SetLayeredWindowAttributes(hwnd, 0, (pct * 255 / 100) as u8, LWA_ALPHA);
            }
        }
        APPLIED.with(|a| a.set((id, pct)));
    }
    #[cfg(not(windows))]
    {
        let _ = w;
        APPLIED.with(|a| a.set((0, pct)));
    }
}

/// Where a window of `size` goes to be in the middle of a screen at `screen`
/// (position) with `screen_size`; never above or left of the screen.
#[cfg_attr(not(windows), allow(dead_code))]
pub(crate) fn centered(screen: (i32, i32), screen_size: (u32, u32), size: (u32, u32)) -> (i32, i32) {
    let x = screen.0 + (screen_size.0 as i32 - size.0 as i32).max(0) / 2;
    let y = screen.1 + (screen_size.1 as i32 - size.1 as i32).max(0) / 2;
    (x, y)
}

/// Where every window is made, and where a window waits before it is shown
/// again: far from every screen. Windows puts a new window on the screen
/// before its first picture is drawn (white for a moment, in its own corner
/// on the left, then it jumped to the middle). Away from the screen nobody
/// sees that; `place` brings the window in once it is drawn.
#[cfg(windows)]
const AWAY: (i32, i32) = (-30000, -30000);

/// The window attributes hook of the backend (main): windows are made away.
#[cfg(windows)]
pub(crate) fn made_away(
    a: slint::winit_030::winit::window::WindowAttributes,
) -> slint::winit_030::winit::window::WindowAttributes {
    a.with_position(slint::winit_030::winit::dpi::PhysicalPosition::new(AWAY.0, AWAY.1))
}

/// Ctrl+C / V / X / A / Z / Y work with every keyboard language: with an
/// Arabic (Russian…) keyboard Windows says the key is "ؤ", not "c", and the
/// text boxes only know the Latin letters. The key's place on the keyboard
/// says which one it is. Called from the single unified per-window event hook.
#[cfg(windows)]
fn handle_latin_shortcut(
    win: &slint::Window,
    ev: &slint::winit_030::winit::event::WindowEvent,
    ctrl: &mut bool,
    alt: &mut bool,
) -> slint::winit_030::EventResult {
    use slint::winit_030::{winit, EventResult};
    use winit::event::{ElementState, WindowEvent};
    use winit::keyboard::{Key, KeyCode, PhysicalKey};
    match ev {
        WindowEvent::ModifiersChanged(m) => {
            *ctrl = m.state().control_key();
            *alt = m.state().alt_key();
        }
        WindowEvent::KeyboardInput { event, .. } if *ctrl && !*alt => {
            let foreign = matches!(&event.logical_key, Key::Character(c) if !c.is_ascii());
            let latin = match event.physical_key {
                PhysicalKey::Code(KeyCode::KeyC) => "c",
                PhysicalKey::Code(KeyCode::KeyV) => "v",
                PhysicalKey::Code(KeyCode::KeyX) => "x",
                PhysicalKey::Code(KeyCode::KeyA) => "a",
                PhysicalKey::Code(KeyCode::KeyZ) => "z",
                PhysicalKey::Code(KeyCode::KeyY) => "y",
                _ => "",
            };
            if foreign && !latin.is_empty() {
                let text: slint::SharedString = latin.into();
                let _ = win.dispatch_event_with_result(if event.state == ElementState::Pressed {
                    slint::platform::WindowEvent::KeyPressed { text }
                } else {
                    slint::platform::WindowEvent::KeyReleased { text }
                });
                return EventResult::PreventDefault;
            }
        }
        _ => {}
    }
    EventResult::Propagate
}

/// Is the (main, left) mouse button held down right now? Windows itself is
/// asked, not the messages the program got.
#[cfg(windows)]
pub(crate) fn left_button_down() -> bool {
    use windows_sys::Win32::UI::Input::KeyboardAndMouse::{GetAsyncKeyState, VK_LBUTTON, VK_RBUTTON};
    use windows_sys::Win32::UI::WindowsAndMessaging::{GetSystemMetrics, SM_SWAPBUTTON};
    // SAFETY: plain queries of the system state
    unsafe {
        // buttons swapped for left-handed use: the main one is the right one
        let main = if GetSystemMetrics(SM_SWAPBUTTON) != 0 { VK_RBUTTON } else { VK_LBUTTON };
        (GetAsyncKeyState(main as i32) as u16 & 0x8000) != 0
    }
}

#[cfg(not(windows))]
pub(crate) fn left_button_down() -> bool {
    true
}

/// Are Ctrl and Shift held down right now (Windows asked)?
#[cfg(windows)]
pub(crate) fn ctrl_shift_held() -> Option<(bool, bool)> {
    use windows_sys::Win32::UI::Input::KeyboardAndMouse::{GetAsyncKeyState, VK_CONTROL, VK_SHIFT};
    // SAFETY: plain queries of the system state
    unsafe {
        let held = |k: u16| (GetAsyncKeyState(k as i32) as u16 & 0x8000) != 0;
        Some((held(VK_CONTROL), held(VK_SHIFT)))
    }
}

#[cfg(not(windows))]
pub(crate) fn ctrl_shift_held() -> Option<(bool, bool)> {
    None
}

/// A hidden window that is shown again waits away from the screen too.
#[cfg(windows)]
pub(crate) fn send_away(w: &slint::Window) {
    use slint::winit_030::{winit, WinitWindowAccessor};
    w.with_winit_window(|win: &winit::window::Window| {
        if !win.is_maximized() && win.is_visible() != Some(true) {
            win.set_outer_position(winit::dpi::PhysicalPosition::new(AWAY.0, AWAY.1));
        }
    });
}

#[cfg(not(windows))]
pub(crate) fn send_away(_w: &slint::Window) {}

#[cfg(windows)]
fn has_system_window(w: &slint::Window) -> bool {
    use slint::winit_030::{winit, WinitWindowAccessor};
    w.with_winit_window(|_: &winit::window::Window| ()).is_some()
}

#[cfg(not(windows))]
fn has_system_window(_w: &slint::Window) -> bool {
    true
}

#[cfg(windows)]
fn place_now(w: &slint::Window, maximizable: bool) {
    use slint::winit_030::{winit, WinitWindowAccessor};
    w.with_winit_window(|win: &winit::window::Window| place_winit(win, maximizable));
}

#[cfg(windows)]
fn place_winit(win: &slint::winit_030::winit::window::Window, maximizable: bool) {
    use slint::winit_030::winit;
    use winit::window::WindowButtons;
    if !win.is_decorated() {
        // a window drawn without the Windows frame: its buttons are not
        // touched (that gives it back a hidden Windows title bar)
    } else if maximizable {
        // the main window: its maximize button (full screen)
        win.set_resizable(true);
        win.set_enabled_buttons(WindowButtons::all());
    } else {
        win.set_enabled_buttons(WindowButtons::CLOSE | WindowButtons::MINIMIZE);
        if win.is_maximized() {
            win.set_maximized(false);
        }
    }
    if win.is_maximized() {
        // it fills its screen already
        return;
    }
    // the screen of the mouse (where the user is working), else the main one
    let monitor = cursor_monitor(win).or_else(|| win.primary_monitor()).or_else(|| win.current_monitor());
    if let Some(m) = monitor {
        let (p, s, o) = (m.position(), m.size(), win.outer_size());
        let (x, y) = centered((p.x, p.y), (s.width, s.height), (o.width, o.height));
        win.set_outer_position(winit::dpi::PhysicalPosition::new(x, y));
    }
}

/// The screen the mouse pointer is on.
#[cfg(windows)]
fn cursor_monitor(win: &slint::winit_030::winit::window::Window) -> Option<slint::winit_030::winit::monitor::MonitorHandle> {
    let mut pt = windows_sys::Win32::Foundation::POINT { x: 0, y: 0 };
    // SAFETY: writes the pointer position into `pt`
    if unsafe { windows_sys::Win32::UI::WindowsAndMessaging::GetCursorPos(&mut pt) } == 0 {
        return None;
    }
    win.available_monitors().find(|m| {
        let (p, s) = (m.position(), m.size());
        pt.x >= p.x && pt.x < p.x + s.width as i32 && pt.y >= p.y && pt.y < p.y + s.height as i32
    })
}

#[cfg(not(windows))]
fn place_now(_w: &slint::Window, _maximizable: bool) {}

/// Time for the first picture of a window that was just put on its place
/// away from the screen.
const FIRST_PICTURE: std::time::Duration = std::time::Duration::from_millis(70);

/// A window was just opened (away from the screen): once it is drawn it
/// comes to the middle of the screen and, except for the main window,
/// loses its maximize button.
pub(crate) fn place<C>(weak: slint::Weak<C>, maximizable: bool)
where
    C: ComponentHandle + 'static,
    for<'a> crate::Theme<'a>: slint::Global<'a, C>,
{
    place_then(weak, maximizable, || {});
}

/// The same, and `then` once the window is on the screen.
pub(crate) fn place_then<C>(weak: slint::Weak<C>, maximizable: bool, then: impl FnOnce() + 'static)
where
    C: ComponentHandle + 'static,
    for<'a> crate::Theme<'a>: slint::Global<'a, C>,
{
    wait_for_picture(weak, maximizable, Box::new(then), 0, false);
}

fn wait_for_picture<C>(weak: slint::Weak<C>, maximizable: bool, then: Box<dyn FnOnce()>, tries: u32, seen: bool)
where
    C: ComponentHandle + 'static,
    for<'a> crate::Theme<'a>: slint::Global<'a, C>,
{
    // the system window is made a moment after show(): when it is there,
    // one more moment for its first picture
    let wait = if tries == 0 || seen { FIRST_PICTURE } else { std::time::Duration::from_millis(20) };
    slint::Timer::single_shot(wait, move || {
        let Some(c) = weak.upgrade() else { return };
        if !c.window().is_visible() {
            return;
        }
        let there = has_system_window(c.window());
        if there && (seen || tries == 0) {
            place_now(c.window(), maximizable);
            // on the screen now: drawn whole (Windows kept nothing of what
            // was drawn away from the screen; only changed parts were drawn
            // again and the rest stayed white)
            repaint_all(&c);
            c.window().request_redraw();
            then();
        } else if there {
            wait_for_picture(weak, maximizable, then, tries + 1, true);
        } else if tries < 250 {
            wait_for_picture(weak, maximizable, then, tries + 1, false);
        } else {
            then();
        }
    });
}

/// What the taskbar button of a window shows.
#[derive(Clone, Copy, Debug, PartialEq)]
pub(crate) enum TaskbarProgress {
    Off,
    /// size unknown: a moving bar
    Busy,
    Normal(u64, u64),
    Paused(u64, u64),
    Error(u64, u64),
}

#[cfg(windows)]
mod taskbar {
    use std::ffi::c_void;
    use windows_sys::core::GUID;
    use windows_sys::Win32::Foundation::HWND;
    use windows_sys::Win32::System::Com::{CoCreateInstance, CoInitializeEx, CLSCTX_INPROC_SERVER, COINIT_APARTMENTTHREADED};

    // ITaskbarList3 (shobjidl.h), in the order of its methods
    #[repr(C)]
    struct Vtbl {
        _query_interface: usize,
        _add_ref: usize,
        _release: usize,
        hr_init: unsafe extern "system" fn(*mut c_void) -> i32,
        _add_tab: usize,
        _delete_tab: usize,
        _activate_tab: usize,
        _set_active_alt: usize,
        _mark_fullscreen_window: usize,
        set_progress_value: unsafe extern "system" fn(*mut c_void, HWND, u64, u64) -> i32,
        set_progress_state: unsafe extern "system" fn(*mut c_void, HWND, i32) -> i32,
    }

    const CLSID_TASKBAR_LIST: GUID = GUID::from_u128(0x56fdf344_fd6d_11d0_958a_006097c9a090);
    const IID_ITASKBAR_LIST3: GUID = GUID::from_u128(0xea1afb91_9e28_4b86_90e9_9e9f8a5eefaf);
    pub const NOPROGRESS: i32 = 0;
    pub const INDETERMINATE: i32 = 1;
    pub const NORMAL: i32 = 2;
    pub const ERROR: i32 = 4;
    pub const PAUSED: i32 = 8;

    thread_local! {
        // made once on the UI thread and kept for the life of the program
        static LIST: usize = unsafe {
            let _ = CoInitializeEx(std::ptr::null(), COINIT_APARTMENTTHREADED as _);
            let mut p: *mut c_void = std::ptr::null_mut();
            let hr = CoCreateInstance(&CLSID_TASKBAR_LIST, std::ptr::null_mut(), CLSCTX_INPROC_SERVER, &IID_ITASKBAR_LIST3, &mut p);
            if hr < 0 || p.is_null() {
                0
            } else {
                let vt = *(p as *const *const Vtbl);
                ((*vt).hr_init)(p);
                p as usize
            }
        };
    }

    pub fn set(hwnd: isize, state: i32, value: Option<(u64, u64)>) {
        LIST.with(|&p| {
            if p == 0 {
                return;
            }
            let p = p as *mut c_void;
            // SAFETY: p is the ITaskbarList3 made above (never released);
            // hwnd is a live window of this program
            unsafe {
                let vt = *(p as *const *const Vtbl);
                ((*vt).set_progress_state)(p, hwnd as HWND, state);
                if let Some((done, total)) = value {
                    ((*vt).set_progress_value)(p, hwnd as HWND, done, total.max(1));
                }
            }
        });
    }
}

/// Show `p` on the taskbar button of `w` (the window may be minimized).
pub(crate) fn taskbar_progress(w: &slint::Window, p: TaskbarProgress) {
    #[cfg(windows)]
    {
        use taskbar::*;
        let Some(hwnd) = hwnd_of(w) else { return };
        match p {
            TaskbarProgress::Off => set(hwnd, NOPROGRESS, None),
            TaskbarProgress::Busy => set(hwnd, INDETERMINATE, None),
            TaskbarProgress::Normal(d, t) => set(hwnd, NORMAL, Some((d, t))),
            TaskbarProgress::Paused(d, t) => set(hwnd, PAUSED, Some((d, t))),
            TaskbarProgress::Error(d, t) => set(hwnd, ERROR, Some((d, t))),
        }
    }
    #[cfg(not(windows))]
    {
        let _ = (w, p);
    }
}

/// Drag a finished file out of the program: the user drops it on the
/// desktop, a folder, a chat... As in Explorer: moved within the same
/// drive, copied to another (Shift moves, Ctrl copies). Returns when the
/// mouse is let go.
pub(crate) fn drag_file_out(w: &slint::Window, path: &std::path::Path) {
    #[cfg(windows)]
    {
        use std::ffi::c_void;
        use std::os::windows::ffi::OsStrExt;
        use windows_sys::core::GUID;
        use windows_sys::Win32::System::Ole::{OleInitialize, DROPEFFECT_COPY, DROPEFFECT_LINK, DROPEFFECT_MOVE};
        use windows_sys::Win32::UI::Shell::Common::ITEMIDLIST;
        use windows_sys::Win32::UI::Shell::{
            ILClone, ILCreateFromPathW, ILFindLastID, ILFree, ILRemoveLastID, SHCreateDataObject, SHDoDragDrop,
        };
        const IID_IDATA_OBJECT: GUID = GUID::from_u128(0x0000010e_0000_0000_c000_000000000046);

        let Some(hwnd) = hwnd_of(w) else { return };
        if !path.is_file() {
            return;
        }
        let wide: Vec<u16> = path.as_os_str().encode_wide().chain(std::iter::once(0)).collect();
        // SAFETY: `wide` is a NUL-terminated path that outlives the calls; the
        // item list and the data object are freed / released exactly once
        unsafe {
            let _ = OleInitialize(std::ptr::null_mut());
            let pidl = ILCreateFromPathW(wide.as_ptr());
            if pidl.is_null() {
                return;
            }
            // the folder + the file's own item inside it: what Explorer itself
            // hands out (a full path item alone gives an object nobody accepts)
            let parent = ILClone(pidl);
            if parent.is_null() {
                ILFree(pidl);
                return;
            }
            ILRemoveLastID(parent);
            let child = ILFindLastID(pidl) as *const ITEMIDLIST;
            let items: [*const ITEMIDLIST; 1] = [child];
            let mut obj: *mut c_void = std::ptr::null_mut();
            let hr = SHCreateDataObject(parent, 1, items.as_ptr(), std::ptr::null_mut(), &IID_IDATA_OBJECT, &mut obj);
            if hr >= 0 && !obj.is_null() {
                let mut effect = 0;
                // no drop source of our own: the shell's standard one; copy,
                // move or a shortcut, as the place it is dropped on chooses
                let _ = SHDoDragDrop(
                    hwnd as _,
                    obj as _,
                    std::ptr::null_mut(),
                    DROPEFFECT_COPY | DROPEFFECT_MOVE | DROPEFFECT_LINK,
                    &mut effect,
                );
                // IUnknown::Release is the third entry of every COM object's table
                let vt = *(obj as *const *const [usize; 3]);
                let release: unsafe extern "system" fn(*mut c_void) -> u32 = std::mem::transmute((*vt)[2]);
                release(obj);
            }
            ILFree(parent);
            ILFree(pidl);
        }
    }
    #[cfg(not(windows))]
    {
        let _ = (w, path);
    }
}

/// Draw all of `c` again at the next frame (not only what changed).
pub(crate) fn repaint_all<C>(c: &C)
where
    C: ComponentHandle,
    for<'a> crate::Theme<'a>: slint::Global<'a, C>,
{
    let t = c.global::<crate::Theme>();
    t.set_repaint(t.get_repaint().wrapping_add(1));
}

/// Drag-and-drop events from browsers or Explorer (files, URLs, or text).
#[derive(Debug, Clone)]
pub enum DropEvent {
    Enter,
    Leave,
    Drop { files: Vec<std::path::PathBuf>, text: String },
}

/// The windows are drawn by the processor, and only the parts that changed
/// are drawn again. When Windows throws away what a window showed (it was
/// hidden next to the clock, the screen slept, the size or the scale
/// changed...), the rest stayed black. So the whole window is drawn again
/// whenever that can have happened, and at most once a second whenever
/// Windows asks for a picture.
pub(crate) fn keep_drawn<C>(c: &C)
where
    C: ComponentHandle + 'static,
    for<'a> crate::Theme<'a>: slint::Global<'a, C>,
{
    repaint_all(c);
    hook_window(c, None);
}

/// The same, plus full drag-and-drop support (files from Explorer and links/text from browsers).
pub(crate) fn keep_drawn_with_drop<C>(c: &C, on_drop: impl Fn(DropEvent) + 'static)
where
    C: ComponentHandle + 'static,
    for<'a> crate::Theme<'a>: slint::Global<'a, C>,
{
    repaint_all(c);
    hook_window(c, Some(std::rc::Rc::new(on_drop)));
}

/// `w.keep_drawn()` on any window (a reference to one too).
pub(crate) trait KeepDrawn {
    fn keep_drawn(&self);
}

impl<C> KeepDrawn for C
where
    C: ComponentHandle + 'static,
    for<'a> crate::Theme<'a>: slint::Global<'a, C>,
{
    fn keep_drawn(&self) {
        keep_drawn(self);
    }
}

thread_local! {
    // Windows whose unified hook is already installed (key -> has_drop).
    // A plain keep_drawn() never overwrites an existing hook on the same window;
    // keep_drawn_with_drop() upgrades a plain hook to include drag-and-drop.
    static HOOKED: std::cell::RefCell<std::collections::HashMap<usize, bool>> = std::cell::RefCell::new(std::collections::HashMap::new());
}

#[cfg(windows)]
fn hook_window<C>(c: &C, on_drop: Option<std::rc::Rc<dyn Fn(DropEvent)>>)
where
    C: ComponentHandle + 'static,
    for<'a> crate::Theme<'a>: slint::Global<'a, C>,
{
    use slint::winit_030::{winit, EventResult, WinitWindowAccessor};
    use winit::event::WindowEvent;
    let key = c.window() as *const slint::Window as usize;
    let want_drop = on_drop.is_some();
    let skip = HOOKED.with(|h| {
        let mut h = h.borrow_mut();
        match h.get(&key).copied() {
            Some(true) if !want_drop => true,
            Some(false) if !want_drop => true,
            _ => {
                h.insert(key, want_drop);
                false
            }
        }
    });
    if skip {
        // Still make sure the Win32 subclass / OLE drop target is attached once HWND exists.
        if let Some(h) = hwnd_of(c.window()) {
            lost::watch(h);
        }
        return;
    }
    if let Some(h) = hwnd_of(c.window()) {
        lost::watch(h);
        if let Some(cb) = &on_drop {
            ole_drop::attach(h, cb.clone());
        }
    }
    let weak = c.as_weak();
    let last = Cell::new(std::time::Instant::now());
    let mut ctrl = false;
    let mut alt = false;
    c.window().on_winit_window_event(move |w, ev| {
        if handle_latin_shortcut(w, ev, &mut ctrl, &mut alt) == EventResult::PreventDefault {
            return EventResult::PreventDefault;
        }
        if let Some(h) = hwnd_of(w) {
            lost::watch(h);
            if let Some(cb) = &on_drop {
                ole_drop::attach(h, cb.clone());
            }
        }
        let all = |weak: &slint::Weak<C>| {
            if let Some(c) = weak.upgrade() {
                repaint_all(&c);
            }
        };
        match ev {
            // Fallback file drop events if OLE RegisterDragDrop could not attach
            WindowEvent::HoveredFile(_) => {
                if let Some(cb) = &on_drop {
                    if !hwnd_of(w).is_some_and(ole_drop::is_attached) {
                        cb(DropEvent::Enter);
                    }
                }
            }
            WindowEvent::HoveredFileCancelled => {
                if let Some(cb) = &on_drop {
                    if !hwnd_of(w).is_some_and(ole_drop::is_attached) {
                        cb(DropEvent::Leave);
                    }
                }
            }
            WindowEvent::DroppedFile(p) => {
                if let Some(cb) = &on_drop {
                    if !hwnd_of(w).is_some_and(ole_drop::is_attached) {
                        cb(DropEvent::Drop { files: vec![p.clone()], text: String::new() });
                    }
                }
            }
            WindowEvent::Moved(_) if last.get().elapsed() > std::time::Duration::from_millis(150) => {
                last.set(std::time::Instant::now());
                all(&weak);
                if let Some(c) = weak.upgrade() {
                    c.window().request_redraw();
                }
            }
            WindowEvent::Resized(_)
            | WindowEvent::Focused(true)
            | WindowEvent::Occluded(false)
            | WindowEvent::ScaleFactorChanged { .. }
            | WindowEvent::ThemeChanged(_) => {
                last.set(std::time::Instant::now());
                all(&weak);
            }
            WindowEvent::RedrawRequested if hwnd_of(w).is_some_and(lost::take) => {
                last.set(std::time::Instant::now());
                all(&weak);
            }
            WindowEvent::RedrawRequested if last.get().elapsed() > std::time::Duration::from_secs(1) => {
                last.set(std::time::Instant::now());
                all(&weak);
            }
            _ => {}
        }
        EventResult::Propagate
    });
}

/// Native Win32 OLE IDropTarget accepting CF_HDROP (files), UniformResourceLocatorW
/// (links dragged directly from browsers), and CF_UNICODETEXT (selected text/URLs).
#[cfg(windows)]
mod ole_drop {
    use super::DropEvent;
    use std::cell::RefCell;
    use std::collections::HashSet;
    use std::ffi::c_void;
    use std::path::PathBuf;
    use std::rc::Rc;
    use std::sync::atomic::{AtomicU32, Ordering};
    use windows_sys::core::GUID;
    use windows_sys::Win32::Foundation::{E_NOINTERFACE, HWND, POINTL, S_OK};
    use windows_sys::Win32::System::Com::{DVASPECT_CONTENT, FORMATETC, STGMEDIUM, TYMED_HGLOBAL};
    use windows_sys::Win32::System::DataExchange::RegisterClipboardFormatW;
    use windows_sys::Win32::System::Memory::{GlobalLock, GlobalUnlock};
    use windows_sys::Win32::System::Ole::{
        OleInitialize, RegisterDragDrop, ReleaseStgMedium, RevokeDragDrop, DROPEFFECT_COPY, DROPEFFECT_NONE,
    };
    use windows_sys::Win32::UI::Shell::DragQueryFileW;

    const CF_UNICODETEXT: u16 = 13;
    const CF_HDROP: u16 = 15;
    const IID_IUNKNOWN: GUID = GUID::from_u128(0x00000000_0000_0000_c000_000000000046);
    const IID_IDROP_TARGET: GUID = GUID::from_u128(0x00000122_0000_0000_c000_000000000046);

    thread_local! {
        static ATTACHED: RefCell<HashSet<isize>> = RefCell::new(HashSet::new());
        static CF_URL_W: u16 = unsafe {
            let name: Vec<u16> = "UniformResourceLocatorW\0".encode_utf16().collect();
            RegisterClipboardFormatW(name.as_ptr()) as u16
        };
    }

    pub(super) fn is_attached(hwnd: isize) -> bool {
        ATTACHED.with(|a| a.borrow().contains(&hwnd))
    }

    pub(super) fn detach(hwnd: isize) {
        if ATTACHED.with(|a| a.try_borrow_mut().map(|mut s| s.remove(&hwnd)).unwrap_or(false)) {
            unsafe {
                let _ = RevokeDragDrop(hwnd as HWND);
            }
        }
    }

    pub(super) fn attach(hwnd: isize, cb: Rc<dyn Fn(DropEvent)>) {
        let already = ATTACHED.with(|a| a.borrow().contains(&hwnd));
        if already {
            return;
        }
        unsafe {
            let _ = OleInitialize(std::ptr::null_mut());
            // Replace winit's file-only drop target with our rich OLE drop target.
            let _ = RevokeDragDrop(hwnd as HWND);
            let target = Box::into_raw(Box::new(DropTarget {
                vtbl: &VTBL,
                refs: AtomicU32::new(1),
                accepted: false,
                cb,
            }));
            let hr = RegisterDragDrop(hwnd as HWND, target as *mut c_void);
            // Release our initial ref (RegisterDragDrop AddRefs on success; frees on failure).
            release(target as *mut c_void);
            if hr >= 0 {
                ATTACHED.with(|a| {
                    a.borrow_mut().insert(hwnd);
                });
            }
        }
    }

    #[repr(C)]
    struct DropTargetVtbl {
        query_interface: unsafe extern "system" fn(*mut c_void, *const GUID, *mut *mut c_void) -> i32,
        add_ref: unsafe extern "system" fn(*mut c_void) -> u32,
        release: unsafe extern "system" fn(*mut c_void) -> u32,
        drag_enter: unsafe extern "system" fn(*mut c_void, *mut c_void, u32, POINTL, *mut u32) -> i32,
        drag_over: unsafe extern "system" fn(*mut c_void, u32, POINTL, *mut u32) -> i32,
        drag_leave: unsafe extern "system" fn(*mut c_void) -> i32,
        drop: unsafe extern "system" fn(*mut c_void, *mut c_void, u32, POINTL, *mut u32) -> i32,
    }

    static VTBL: DropTargetVtbl = DropTargetVtbl {
        query_interface,
        add_ref,
        release,
        drag_enter,
        drag_over,
        drag_leave,
        drop: drop_fn,
    };

    #[repr(C)]
    struct DropTarget {
        vtbl: &'static DropTargetVtbl,
        refs: AtomicU32,
        accepted: bool,
        cb: Rc<dyn Fn(DropEvent)>,
    }

    #[repr(C)]
    struct DataObjectVtbl {
        _qi: usize,
        _add_ref: usize,
        _release: usize,
        get_data: unsafe extern "system" fn(*mut c_void, *const FORMATETC, *mut STGMEDIUM) -> i32,
        _get_data_here: usize,
        query_get_data: unsafe extern "system" fn(*mut c_void, *const FORMATETC) -> i32,
    }

    fn fmt(cf: u16) -> FORMATETC {
        FORMATETC {
            cfFormat: cf,
            ptd: std::ptr::null_mut(),
            dwAspect: DVASPECT_CONTENT,
            lindex: -1,
            tymed: TYMED_HGLOBAL as u32,
        }
    }

    unsafe fn has_format(obj: *mut c_void, cf: u16) -> bool {
        if obj.is_null() || cf == 0 {
            return false;
        }
        let vt = *(obj as *const *const DataObjectVtbl);
        let f = fmt(cf);
        ((*vt).query_get_data)(obj, &f) == S_OK
    }

    unsafe fn get_hglobal_wide(obj: *mut c_void, cf: u16) -> Option<String> {
        if obj.is_null() || cf == 0 {
            return None;
        }
        let vt = *(obj as *const *const DataObjectVtbl);
        let f = fmt(cf);
        let mut med: STGMEDIUM = std::mem::zeroed();
        if ((*vt).get_data)(obj, &f, &mut med) != S_OK {
            return None;
        }
        let mut out = None;
        if med.tymed == TYMED_HGLOBAL as u32 && !med.u.hGlobal.is_null() {
            let ptr = GlobalLock(med.u.hGlobal) as *const u16;
            if !ptr.is_null() {
                let mut len = 0usize;
                while len < 65536 && *ptr.add(len) != 0 {
                    len += 1;
                }
                let slice = std::slice::from_raw_parts(ptr, len);
                out = Some(String::from_utf16_lossy(slice));
                GlobalUnlock(med.u.hGlobal);
            }
        }
        ReleaseStgMedium(&mut med);
        out
    }

    unsafe fn get_hdrop_files(obj: *mut c_void) -> Vec<PathBuf> {
        let mut out = Vec::new();
        if obj.is_null() {
            return out;
        }
        let vt = *(obj as *const *const DataObjectVtbl);
        let f = fmt(CF_HDROP);
        let mut med: STGMEDIUM = std::mem::zeroed();
        if ((*vt).get_data)(obj, &f, &mut med) != S_OK {
            return out;
        }
        if med.tymed == TYMED_HGLOBAL as u32 && !med.u.hGlobal.is_null() {
            let hdrop = med.u.hGlobal as _;
            let count = DragQueryFileW(hdrop, u32::MAX, std::ptr::null_mut(), 0);
            for i in 0..count.min(256) {
                let len = DragQueryFileW(hdrop, i, std::ptr::null_mut(), 0);
                if len > 0 && len < 4096 {
                    let mut buf = vec![0u16; (len + 1) as usize];
                    let got = DragQueryFileW(hdrop, i, buf.as_mut_ptr(), buf.len() as u32);
                    if got > 0 {
                        out.push(PathBuf::from(String::from_utf16_lossy(&buf[..got as usize])));
                    }
                }
            }
        }
        ReleaseStgMedium(&mut med);
        out
    }

    unsafe extern "system" fn query_interface(this: *mut c_void, riid: *const GUID, ppv: *mut *mut c_void) -> i32 {
        if ppv.is_null() || riid.is_null() {
            return E_NOINTERFACE;
        }
        let id = &*riid;
        let eq = |a: &GUID, b: &GUID| a.data1 == b.data1 && a.data2 == b.data2 && a.data3 == b.data3 && a.data4 == b.data4;
        if eq(id, &IID_IUNKNOWN) || eq(id, &IID_IDROP_TARGET) {
            add_ref(this);
            *ppv = this;
            S_OK
        } else {
            *ppv = std::ptr::null_mut();
            E_NOINTERFACE
        }
    }

    unsafe extern "system" fn add_ref(this: *mut c_void) -> u32 {
        let me = &*(this as *const DropTarget);
        me.refs.fetch_add(1, Ordering::Relaxed) + 1
    }

    unsafe extern "system" fn release(this: *mut c_void) -> u32 {
        let me = &*(this as *const DropTarget);
        let prev = me.refs.fetch_sub(1, Ordering::Release);
        if prev == 1 {
            std::sync::atomic::fence(Ordering::Acquire);
            drop(Box::from_raw(this as *mut DropTarget));
            0
        } else {
            prev - 1
        }
    }

    unsafe extern "system" fn drag_enter(this: *mut c_void, data: *mut c_void, _key: u32, _pt: POINTL, effect: *mut u32) -> i32 {
        let me = &mut *(this as *mut DropTarget);
        let cf_url = CF_URL_W.with(|c| *c);
        let ok = has_format(data, CF_HDROP) || has_format(data, cf_url) || has_format(data, CF_UNICODETEXT);
        me.accepted = ok;
        if !effect.is_null() {
            *effect = if ok { DROPEFFECT_COPY } else { DROPEFFECT_NONE };
        }
        if ok {
            (me.cb)(DropEvent::Enter);
        }
        S_OK
    }

    unsafe extern "system" fn drag_over(this: *mut c_void, _key: u32, _pt: POINTL, effect: *mut u32) -> i32 {
        let me = &*(this as *const DropTarget);
        if !effect.is_null() {
            *effect = if me.accepted { DROPEFFECT_COPY } else { DROPEFFECT_NONE };
        }
        S_OK
    }

    unsafe extern "system" fn drag_leave(this: *mut c_void) -> i32 {
        let me = &mut *(this as *mut DropTarget);
        me.accepted = false;
        (me.cb)(DropEvent::Leave);
        S_OK
    }

    unsafe extern "system" fn drop_fn(this: *mut c_void, data: *mut c_void, _key: u32, _pt: POINTL, effect: *mut u32) -> i32 {
        let me = &mut *(this as *mut DropTarget);
        me.accepted = false;
        let files = get_hdrop_files(data);
        let cf_url = CF_URL_W.with(|c| *c);
        let text = get_hglobal_wide(data, cf_url)
            .filter(|s| !s.trim().is_empty())
            .or_else(|| get_hglobal_wide(data, CF_UNICODETEXT))
            .unwrap_or_default();
        if !effect.is_null() {
            *effect = if !files.is_empty() || !text.trim().is_empty() { DROPEFFECT_COPY } else { DROPEFFECT_NONE };
        }
        (me.cb)(DropEvent::Drop { files, text });
        S_OK
    }
}

/// The parts of our windows Windows says must be painted again (it lost
/// them). The toolkit is asked to draw only what changed and puts only that
/// on the screen, so a window that lost its picture stayed half empty; with
/// this, such a window is drawn again whole.
#[cfg(windows)]
mod lost {
    use std::cell::RefCell;
    use std::collections::HashSet;
    use windows_sys::Win32::Foundation::{HWND, LPARAM, LRESULT, WPARAM};
    use windows_sys::Win32::Graphics::Gdi::GetUpdateRect;
    use windows_sys::Win32::UI::Shell::{DefSubclassProc, RemoveWindowSubclass, SetWindowSubclass};
    use windows_sys::Win32::UI::WindowsAndMessaging::{WM_NCDESTROY, WM_PAINT};

    thread_local! {
        // windows whose messages we see first
        static WATCHED: RefCell<HashSet<isize>> = RefCell::new(HashSet::new());
        // windows Windows asked to paint (part of what they showed is gone)
        static LOST: RefCell<HashSet<isize>> = RefCell::new(HashSet::new());
    }

    // "ADM1": our mark among the window's procedures
    const ID: usize = 0x4144_4D31;

    unsafe extern "system" fn proc_(hwnd: HWND, msg: u32, wp: WPARAM, lp: LPARAM, _id: usize, _data: usize) -> LRESULT {
        let key = hwnd as isize;
        if msg == WM_PAINT {
            // SAFETY: our own live window; only asks whether part of it must be painted
            if unsafe { GetUpdateRect(hwnd, std::ptr::null_mut(), 0) } != 0 {
                LOST.with(|l| {
                    if let Ok(mut l) = l.try_borrow_mut() {
                        l.insert(key);
                    }
                });
            }
        } else if msg == WM_NCDESTROY {
            super::ole_drop::detach(key);
            // SAFETY: the procedure we set on this window, taken off as it goes away
            unsafe { RemoveWindowSubclass(hwnd, Some(proc_), ID) };
            for set in [&WATCHED, &LOST] {
                set.with(|s| {
                    if let Ok(mut s) = s.try_borrow_mut() {
                        s.remove(&key);
                    }
                });
            }
        }
        // SAFETY: passes the message on, as every such procedure must
        unsafe { DefSubclassProc(hwnd, msg, wp, lp) }
    }

    /// See the paint requests of `hwnd` (once per window).
    pub(super) fn watch(hwnd: isize) {
        let new = WATCHED.with(|w| w.try_borrow_mut().map(|mut w| w.insert(hwnd)).unwrap_or(false));
        if new {
            // SAFETY: a live window of this thread (the toolkit's); our
            // procedure passes every message on to the toolkit's
            unsafe { SetWindowSubclass(hwnd as HWND, Some(proc_), ID, 0) };
        }
    }

    /// Whether `hwnd` lost part of its picture since this was last asked.
    pub(super) fn take(hwnd: isize) -> bool {
        LOST.with(|l| l.try_borrow_mut().map(|mut l| l.remove(&hwnd)).unwrap_or(false))
    }
}

#[cfg(not(windows))]
fn hook_window<C>(c: &C, _on_drop: Option<std::rc::Rc<dyn Fn(DropEvent)>>)
where
    C: ComponentHandle + 'static,
    for<'a> crate::Theme<'a>: slint::Global<'a, C>,
{
    let _ = c;
    let _ = &HOOKED;
}

/// A file / folder picker that belongs to `w`: it stays on top of it and
/// `w` waits for it.
#[cfg(windows)]
pub(crate) fn on_top_of(dlg: rfd::FileDialog, w: &slint::Window) -> rfd::FileDialog {
    dlg.set_parent(&w.window_handle())
}

#[cfg(not(windows))]
pub(crate) fn on_top_of(dlg: rfd::FileDialog, _w: &slint::Window) -> rfd::FileDialog {
    dlg
}

/// The window of ours the user is working in (in front), if any.
#[cfg(windows)]
fn own_front_window() -> Option<isize> {
    use windows_sys::Win32::UI::WindowsAndMessaging::{GetForegroundWindow, GetWindowThreadProcessId};
    // SAFETY: plain queries about the window in front; `pid` is a local
    let (hwnd, pid) = unsafe {
        let h = GetForegroundWindow();
        let mut pid = 0u32;
        GetWindowThreadProcessId(h, &mut pid);
        (h, pid)
    };
    (!hwnd.is_null() && pid == std::process::id()).then_some(hwnd as isize)
}

#[cfg(windows)]
struct OwnWindow(isize);

#[cfg(windows)]
impl raw_window_handle::HasWindowHandle for OwnWindow {
    fn window_handle(&self) -> Result<raw_window_handle::WindowHandle<'_>, raw_window_handle::HandleError> {
        use raw_window_handle::{HandleError, RawWindowHandle, Win32WindowHandle, WindowHandle};
        let raw = Win32WindowHandle::new(std::num::NonZeroIsize::new(self.0).ok_or(HandleError::Unavailable)?);
        // SAFETY: the handle is of a window of ours that is open now; the
        // message box using it is shown and closed before we go on
        Ok(unsafe { WindowHandle::borrow_raw(RawWindowHandle::Win32(raw)) })
    }
}

#[cfg(windows)]
impl raw_window_handle::HasDisplayHandle for OwnWindow {
    fn display_handle(&self) -> Result<raw_window_handle::DisplayHandle<'_>, raw_window_handle::HandleError> {
        Ok(raw_window_handle::DisplayHandle::windows())
    }
}

/// A message box that belongs to the window in front: it opens on top of
/// it (never hidden behind, which looked like the program had frozen).
pub(crate) fn msg_box() -> rfd::MessageDialog {
    let d = rfd::MessageDialog::new();
    #[cfg(windows)]
    if let Some(h) = own_front_window() {
        return d.set_parent(&OwnWindow(h));
    }
    d
}

/// The same for file / folder pickers.
pub(crate) fn file_box() -> rfd::FileDialog {
    // the windows wait for the picker: no "does not answer" meanwhile (the
    // main timer clears this once the windows move again)
    crate::api::UI_WAITS.store(true, std::sync::atomic::Ordering::Relaxed);
    let d = rfd::FileDialog::new();
    #[cfg(windows)]
    if let Some(h) = own_front_window() {
        return d.set_parent(&OwnWindow(h));
    }
    d
}

#[cfg(test)]
mod tests {
    use super::centered;

    #[test]
    fn windows_open_in_the_middle() {
        assert_eq!(centered((0, 0), (1920, 1080), (800, 600)), (560, 240));
        // a second screen to the right
        assert_eq!(centered((1920, 0), (1280, 1024), (640, 480)), (2240, 272));
        // bigger than the screen: its top left corner stays on the screen
        assert_eq!(centered((0, 0), (1366, 768), (1600, 900)), (0, 0));
    }
}
