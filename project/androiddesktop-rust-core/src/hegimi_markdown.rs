use crate::{jni_command_result, jni_string_arg};
use jni::objects::{JClass, JString};
use jni::sys::jstring;
use jni::JNIEnv;
use pulldown_cmark::{Event, Options, Parser};

pub fn parse_markdown(markdown: &str) -> Result<String, String> {
    let mut options = Options::empty();
    options.insert(Options::ENABLE_TABLES);
    options.insert(Options::ENABLE_STRIKETHROUGH);
    options.insert(Options::ENABLE_TASKLISTS);
    let events: Vec<Event<'_>> = Parser::new_ext(markdown, options).collect();
    serde_json::to_string(&events).map_err(|error| error.to_string())
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_HegimiReplyPlugin_parseMarkdown(
    mut env: JNIEnv,
    _class: JClass,
    markdown: JString,
) -> jstring {
    let result = jni_string_arg(&mut env, &markdown, "reply markdown")
        .and_then(|markdown| parse_markdown(&markdown));
    jni_command_result(&mut env, result, "reply markdown")
}
