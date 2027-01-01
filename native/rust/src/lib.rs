mod ui_dump;

pub use ui_dump::parse_ui_dump;

/// JNI entry point for `NativeUiParser.parseUiDump(String)`.
///
/// Returns a compact little-endian binary blob:
///   "WPK1" | u32 node_count | node*
///   node = i32 left, top, right, bottom | u8 clickable
///          | string text | string resource_id | string content_desc
///   string = u32 byte_length | UTF-8 bytes
///
/// Java falls back to its original parser when this returns null.
///
/// The JNI function table is read directly so this crate has no third-party
/// dependencies and builds offline with only the Rust standard library.
#[no_mangle]
#[cfg(any(target_os = "android", feature = "host-jni-smoke"))]
pub unsafe extern "system" fn Java_com_ets100_secondary_assist_NativeUiParser_parseUiDump(
    env: *mut JniEnv,
    _class: *mut c_void,
    xml: *mut c_void,
) -> *mut c_void {
    const GET_STRING_LENGTH: usize = 164;
    const GET_STRING_CHARS: usize = 165;
    const RELEASE_STRING_CHARS: usize = 166;
    const NEW_BYTE_ARRAY: usize = 176;
    const SET_BYTE_ARRAY_REGION: usize = 208;

    type GetStringLength = unsafe extern "system" fn(*mut JniEnv, *mut c_void) -> i32;
    type GetStringChars = unsafe extern "system" fn(*mut JniEnv, *mut c_void, *mut u8) -> *const u16;
    type ReleaseStringChars = unsafe extern "system" fn(*mut JniEnv, *mut c_void, *const u16);
    type NewByteArray = unsafe extern "system" fn(*mut JniEnv, i32) -> *mut c_void;
    type SetByteArrayRegion =
        unsafe extern "system" fn(*mut JniEnv, *mut c_void, i32, i32, *const i8);

    unsafe fn function<T: Copy>(env: *mut JniEnv, index: usize) -> Option<T> {
        if env.is_null() {
            return None;
        }
        let table = *env as *const *const c_void;
        if table.is_null() {
            return None;
        }
        let pointer = *table.add(index);
        if pointer.is_null() {
            return None;
        }
        Some(std::mem::transmute_copy(&pointer))
    }

    let Some(get_length) = function::<GetStringLength>(env, GET_STRING_LENGTH) else {
        return std::ptr::null_mut();
    };
    let Some(get_chars) = function::<GetStringChars>(env, GET_STRING_CHARS) else {
        return std::ptr::null_mut();
    };
    let Some(release_chars) = function::<ReleaseStringChars>(env, RELEASE_STRING_CHARS) else {
        return std::ptr::null_mut();
    };
    let Some(new_byte_array) = function::<NewByteArray>(env, NEW_BYTE_ARRAY) else {
        return std::ptr::null_mut();
    };
    let Some(set_region) = function::<SetByteArrayRegion>(env, SET_BYTE_ARRAY_REGION) else {
        return std::ptr::null_mut();
    };

    let length = get_length(env, xml);
    if length < 0 {
        return std::ptr::null_mut();
    }
    let input = if length == 0 {
        String::new()
    } else {
        let chars = get_chars(env, xml, std::ptr::null_mut());
        if chars.is_null() {
            return std::ptr::null_mut();
        }
        let slice = std::slice::from_raw_parts(chars, length as usize);
        let text = String::from_utf16_lossy(slice);
        release_chars(env, xml, chars);
        text
    };

    let output = ui_dump::parse_ui_dump(&input);
    if output.len() > i32::MAX as usize {
        return std::ptr::null_mut();
    }
    let array = new_byte_array(env, output.len() as i32);
    if array.is_null() {
        return std::ptr::null_mut();
    }
    set_region(
        env,
        array,
        0,
        output.len() as i32,
        output.as_ptr() as *const i8,
    );
    array
}

#[cfg(any(target_os = "android", feature = "host-jni-smoke"))]
type JniEnv = *const *const std::ffi::c_void;
#[cfg(any(target_os = "android", feature = "host-jni-smoke"))]
use std::ffi::c_void;
