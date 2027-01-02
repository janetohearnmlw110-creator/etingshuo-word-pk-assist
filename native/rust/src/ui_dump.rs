use std::collections::HashSet;

const TARGET_PKG: &str = "com.ets100.secondary";
const MAGIC: &[u8; 4] = b"WPK1";

#[derive(Default)]
struct Attrs {
    package: Option<String>,
    text: Option<String>,
    bounds: Option<String>,
    clickable: Option<String>,
    resource_id: Option<String>,
    content_desc: Option<String>,
}

struct Node {
    left: i32,
    top: i32,
    right: i32,
    bottom: i32,
    clickable: bool,
    text: String,
    resource_id: String,
    content_desc: String,
}

pub fn parse_ui_dump(xml: &str) -> Vec<u8> {
    let nodes = parse_nodes(xml.as_bytes()).unwrap_or_default();
    encode(&nodes)
}

fn parse_nodes(bytes: &[u8]) -> Option<Vec<Node>> {
    let mut nodes = Vec::new();
    let mut seen: HashSet<(String, i32, i32, i32, i32)> = HashSet::new();
    let mut cursor = 0usize;

    while cursor < bytes.len() {
        let rel = find_byte(&bytes[cursor..], b'<')?;
        let start = cursor + rel;

        if starts_with(bytes, start, b"<!--") {
            let end = find_subslice(&bytes[start + 4..], b"-->")?;
            cursor = start + 4 + end + 3;
            continue;
        }
        if starts_with(bytes, start, b"<![CDATA[") {
            let end = find_subslice(&bytes[start + 9..], b"]]>")?;
            cursor = start + 9 + end + 3;
            continue;
        }
        if starts_with(bytes, start, b"<?") {
            let end = find_subslice(&bytes[start + 2..], b"?>")?;
            cursor = start + 2 + end + 2;
            continue;
        }
        if starts_with(bytes, start, b"</") {
            cursor = skip_tag(bytes, start + 2)?;
            continue;
        }
        if starts_with(bytes, start, b"<!") {
            cursor = skip_tag(bytes, start + 2)?;
            continue;
        }

        if starts_with(bytes, start, b"<node")
            && matches!(
                bytes.get(start + 5).copied(),
                None | Some(b' ' | b'\t' | b'\r' | b'\n' | b'>' | b'/')
            )
        {
            let (attrs, next) = parse_start_tag(bytes, start + 5)?;
            cursor = next;
            match build_node(&attrs, &mut seen) {
                Ok(Some(node)) => nodes.push(node),
                Ok(None) => {}
                Err(()) => return None,
            }
        } else {
            cursor = skip_tag(bytes, start + 1)?;
        }
    }

    nodes.sort_by(|a, b| a.top.cmp(&b.top).then(a.left.cmp(&b.left)));
    Some(nodes)
}

fn build_node(
    attrs: &Attrs,
    seen: &mut HashSet<(String, i32, i32, i32, i32)>,
) -> Result<Option<Node>, ()> {
    let Some(package) = attrs.package.as_deref() else {
        return Ok(None);
    };
    if package != TARGET_PKG {
        return Ok(None);
    }
    let text = attrs
        .text
        .as_deref()
        .map(|raw| normalize_text(raw))
        .unwrap_or_default();
    // 结算弹窗的关闭按钮可能是无文本图标：仅带 content-desc 或 resource-id
    // 含 close 时也收集，文本留空，由 Java 侧按 desc / resource-id 匹配。
    let has_label = !text.is_empty()
        || attrs
            .content_desc
            .as_deref()
            .map(|value| !value.is_empty())
            .unwrap_or(false)
        || attrs
            .resource_id
            .as_deref()
            .map(|value| value.to_ascii_lowercase().contains("close"))
            .unwrap_or(false);
    if !has_label {
        return Ok(None);
    }
    let Some(raw_bounds) = attrs.bounds.as_deref() else {
        return Ok(None);
    };
    let bounds = match parse_bounds(raw_bounds) {
        Ok(Some(bounds)) => bounds,
        Ok(None) => return Ok(None),
        Err(()) => return Err(()),
    };
    let [left, top, right, bottom] = bounds;
    if right <= left || bottom <= top {
        return Ok(None);
    }
    if !seen.insert((text.clone(), left, top, right, bottom)) {
        return Ok(None);
    }

    let clickable = attrs
        .clickable
        .as_deref()
        .map(|value| value.eq_ignore_ascii_case("true"))
        .unwrap_or(false);
    Ok(Some(Node {
        left,
        top,
        right,
        bottom,
        clickable,
        text,
        resource_id: attrs.resource_id.clone().unwrap_or_default(),
        content_desc: attrs.content_desc.clone().unwrap_or_default(),
    }))
}

fn parse_start_tag(bytes: &[u8], mut cursor: usize) -> Option<(Attrs, usize)> {
    let mut attrs = Attrs::default();
    let len = bytes.len();

    loop {
        while cursor < len && bytes[cursor].is_ascii_whitespace() {
            cursor += 1;
        }
        if cursor >= len {
            return None;
        }
        match bytes[cursor] {
            b'>' => return Some((attrs, cursor + 1)),
            b'/' => {
                if bytes.get(cursor + 1) == Some(&b'>') {
                    return Some((attrs, cursor + 2));
                }
                return None;
            }
            _ => {}
        }

        let name_start = cursor;
        while cursor < len
            && !matches!(
                bytes[cursor],
                b' ' | b'\t' | b'\r' | b'\n' | b'=' | b'>' | b'/'
            )
        {
            cursor += 1;
        }
        if cursor == name_start {
            return None;
        }
        let name = &bytes[name_start..cursor];

        while cursor < len && bytes[cursor].is_ascii_whitespace() {
            cursor += 1;
        }
        if bytes.get(cursor) != Some(&b'=') {
            return None;
        }
        cursor += 1;
        while cursor < len && bytes[cursor].is_ascii_whitespace() {
            cursor += 1;
        }
        let quote = *bytes.get(cursor)?;
        if quote != b'"' && quote != b'\'' {
            return None;
        }
        cursor += 1;
        let value_start = cursor;
        while cursor < len && bytes[cursor] != quote {
            cursor += 1;
        }
        if cursor >= len {
            return None;
        }
        let value = &bytes[value_start..cursor];
        cursor += 1;

        match name {
            b"package" => attrs.package = Some(decode_attribute(value)),
            b"text" => attrs.text = Some(decode_attribute(value)),
            b"bounds" => attrs.bounds = Some(decode_attribute(value)),
            b"clickable" => attrs.clickable = Some(decode_attribute(value)),
            b"resource-id" => attrs.resource_id = Some(decode_attribute(value)),
            b"content-desc" => attrs.content_desc = Some(decode_attribute(value)),
            _ => {}
        }
    }
}

fn skip_tag(bytes: &[u8], mut cursor: usize) -> Option<usize> {
    let mut quote = 0u8;
    while cursor < bytes.len() {
        let byte = bytes[cursor];
        if quote != 0 {
            if byte == quote {
                quote = 0;
            }
        } else if byte == b'"' || byte == b'\'' {
            quote = byte;
        } else if byte == b'>' {
            return Some(cursor + 1);
        }
        cursor += 1;
    }
    None
}

fn parse_bounds(value: &str) -> Result<Option<[i32; 4]>, ()> {
    let bytes = value.as_bytes();
    let mut cursor = 0usize;
    if bytes.first() != Some(&b'[') {
        return Ok(None);
    }
    cursor += 1;

    let left = match parse_coordinate(bytes, &mut cursor) {
        Ok(value) => value,
        Err(CoordinateError::Invalid) => return Ok(None),
        Err(CoordinateError::Overflow) => return Err(()),
    };
    if bytes.get(cursor) != Some(&b',') {
        return Ok(None);
    }
    cursor += 1;
    let top = match parse_coordinate(bytes, &mut cursor) {
        Ok(value) => value,
        Err(CoordinateError::Invalid) => return Ok(None),
        Err(CoordinateError::Overflow) => return Err(()),
    };
    if bytes.get(cursor) != Some(&b']') || bytes.get(cursor + 1) != Some(&b'[') {
        return Ok(None);
    }
    cursor += 2;
    let right = match parse_coordinate(bytes, &mut cursor) {
        Ok(value) => value,
        Err(CoordinateError::Invalid) => return Ok(None),
        Err(CoordinateError::Overflow) => return Err(()),
    };
    if bytes.get(cursor) != Some(&b',') {
        return Ok(None);
    }
    cursor += 1;
    let bottom = match parse_coordinate(bytes, &mut cursor) {
        Ok(value) => value,
        Err(CoordinateError::Invalid) => return Ok(None),
        Err(CoordinateError::Overflow) => return Err(()),
    };
    if bytes.get(cursor) != Some(&b']') || cursor + 1 != bytes.len() {
        return Ok(None);
    }
    Ok(Some([left, top, right, bottom]))
}

enum CoordinateError {
    Invalid,
    Overflow,
}

fn parse_coordinate(bytes: &[u8], cursor: &mut usize) -> Result<i32, CoordinateError> {
    let start = *cursor;
    let mut value: i64 = 0;
    while let Some(byte) = bytes.get(*cursor) {
        if !byte.is_ascii_digit() {
            break;
        }
        value = value * 10 + i64::from(*byte - b'0');
        if value > i64::from(i32::MAX) {
            return Err(CoordinateError::Overflow);
        }
        *cursor += 1;
    }
    if *cursor == start {
        Err(CoordinateError::Invalid)
    } else {
        Ok(value as i32)
    }
}

fn decode_xml(input: &[u8]) -> String {
    if !input.contains(&b'&') {
        return String::from_utf8_lossy(input).into_owned();
    }

    let mut output = String::with_capacity(input.len());
    let mut cursor = 0usize;
    while cursor < input.len() {
        if input[cursor] == b'&' {
            let search_end = (cursor + 16).min(input.len());
            let semicolon = input[cursor + 1..search_end]
                .iter()
                .position(|&byte| byte == b';')
                .map(|offset| cursor + 1 + offset);
            if let Some(end) = semicolon {
                if let Some(ch) = decode_entity(&input[cursor + 1..end]) {
                    output.push(ch);
                    cursor = end + 1;
                    continue;
                }
            }
            output.push('&');
            cursor += 1;
            continue;
        }

        let start = cursor;
        while cursor < input.len() && input[cursor] != b'&' {
            cursor += 1;
        }
        output.push_str(&String::from_utf8_lossy(&input[start..cursor]));
    }
    output
}

/// XML 1.0 attribute-value normalization: literal tab/CR/LF become spaces
/// before entity references are expanded.
fn decode_attribute(input: &[u8]) -> String {
    if input
        .iter()
        .any(|byte| matches!(byte, b'\t' | b'\n' | b'\r'))
    {
        let normalized: Vec<u8> = input
            .iter()
            .map(|&byte| match byte {
                b'\t' | b'\n' | b'\r' => b' ',
                other => other,
            })
            .collect();
        decode_xml(&normalized)
    } else {
        decode_xml(input)
    }
}

fn decode_entity(entity: &[u8]) -> Option<char> {
    match entity {
        b"amp" => Some('&'),
        b"lt" => Some('<'),
        b"gt" => Some('>'),
        b"quot" => Some('"'),
        b"apos" => Some('\''),
        _ if entity.first() == Some(&b'#') => {
            let digits = &entity[1..];
            let (radix, digits) = if matches!(digits.first(), Some(b'x' | b'X')) {
                (16u32, &digits[1..])
            } else {
                (10u32, digits)
            };
            if digits.is_empty() {
                return None;
            }
            let mut value: u32 = 0;
            for &byte in digits {
                let digit = match byte {
                    b'0'..=b'9' => u32::from(byte - b'0'),
                    b'a'..=b'f' if radix == 16 => u32::from(byte - b'a') + 10,
                    b'A'..=b'F' if radix == 16 => u32::from(byte - b'A') + 10,
                    _ => return None,
                };
                value = value.checked_mul(radix)?.checked_add(digit)?;
            }
            char::from_u32(value)
        }
        _ => None,
    }
}

fn normalize_text(raw: &str) -> String {
    let mut output = String::with_capacity(raw.len());
    let mut pending_space = false;
    let mut started = false;

    for ch in raw.chars() {
        let mapped = match ch {
            '\u{00a0}' | '\u{3000}' => ' ',
            '\u{2018}' | '\u{2019}' | '`' => '\'',
            '\u{201c}' | '\u{201d}' => '"',
            other => other,
        };
        if is_ascii_space(mapped) {
            if started {
                pending_space = true;
            }
        } else {
            if pending_space {
                output.push(' ');
                pending_space = false;
            }
            output.push(mapped);
            started = true;
        }
    }

    let trimmed = output.trim_matches(|ch: char| (ch as u32) <= 0x20);
    if trimmed.len() != output.len() {
        output = trimmed.to_owned();
    }
    output
}

fn is_ascii_space(ch: char) -> bool {
    matches!(ch, ' ' | '\t' | '\n' | '\u{000b}' | '\u{000c}' | '\r')
}

fn encode(nodes: &[Node]) -> Vec<u8> {
    let mut output = Vec::with_capacity(8 + nodes.len() * 64);
    output.extend_from_slice(MAGIC);
    output.extend_from_slice(&(nodes.len() as u32).to_le_bytes());
    for node in nodes {
        for value in [node.left, node.top, node.right, node.bottom] {
            output.extend_from_slice(&value.to_le_bytes());
        }
        output.push(u8::from(node.clickable));
        write_string(&mut output, &node.text);
        write_string(&mut output, &node.resource_id);
        write_string(&mut output, &node.content_desc);
    }
    output
}

fn write_string(output: &mut Vec<u8>, value: &str) {
    let bytes = value.as_bytes();
    output.extend_from_slice(&(bytes.len() as u32).to_le_bytes());
    output.extend_from_slice(bytes);
}

fn starts_with(haystack: &[u8], at: usize, needle: &[u8]) -> bool {
    haystack
        .get(at..at.saturating_add(needle.len()))
        .map(|slice| slice == needle)
        .unwrap_or(false)
}

fn find_byte(haystack: &[u8], needle: u8) -> Option<usize> {
    haystack.iter().position(|&byte| byte == needle)
}

fn find_subslice(haystack: &[u8], needle: &[u8]) -> Option<usize> {
    if needle.is_empty() {
        return Some(0);
    }
    haystack
        .windows(needle.len())
        .position(|window| window == needle)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn sample_xml() -> String {
        [
            r#"<?xml version="1.0" encoding="UTF-8"?>"#,
            r#"<hierarchy rotation="0">"#,
            r#"  <!-- <node text="commented" package="com.ets100.secondary" bounds="[0,0][10,10]" /> -->"#,
            r#"  <node index="0" text="  Hello&#160;  world  " resource-id="com.ets100.secondary:id/title" package="com.ets100.secondary" content-desc="Tom &amp; Jerry" clickable="true" bounds="[10,20][110,80]" />"#,
            r#"  <node text="Hello world" package="com.ets100.secondary" clickable="false" bounds="[10,20][110,80]" />"#,
            r#"  <node text="Other app" package="com.other" bounds="[0,0][100,100]" />"#,
            r#"  <node text="No bounds" package="com.ets100.secondary" />"#,
            r#"  <node text="Bad bounds" package="com.ets100.secondary" bounds="[-1,0][10,10]" />"#,
            r#"  <node text="Second" package="com.ets100.secondary" clickable="TRUE" bounds="[5,200][90,260]" />"#,
            r#"  <node text="Same top left" package="com.ets100.secondary" bounds="[20,20][30,30]" />"#,
            r#"</hierarchy>"#,
        ]
        .join("\n")
    }

    #[test]
    fn parses_filters_dedups_and_sorts() {
        let nodes = parse_nodes(sample_xml().as_bytes()).unwrap();
        assert_eq!(nodes.len(), 3);

        assert_eq!(nodes[0].text, "Hello world");
        assert_eq!(nodes[0].resource_id, "com.ets100.secondary:id/title");
        assert_eq!(nodes[0].content_desc, "Tom & Jerry");
        assert!(nodes[0].clickable);
        assert_eq!((nodes[0].left, nodes[0].top, nodes[0].right, nodes[0].bottom), (10, 20, 110, 80));

        assert_eq!(nodes[1].text, "Same top left");
        assert!(!nodes[1].clickable);
        assert_eq!(nodes[2].text, "Second");
        assert!(nodes[2].clickable);
    }

    #[test]
    fn normalizes_like_wordbank_normtext() {
        assert_eq!(normalize_text("  a\t\n b  "), "a b");
        assert_eq!(normalize_text("“hi” ‘there’ `x`"), "\"hi\" 'there' 'x'");
        assert_eq!(normalize_text("a\u{00a0}\u{3000}b"), "a b");
        assert_eq!(normalize_text("\u{0001} a \u{0001}"), "a");
        assert_eq!(normalize_text("   "), "");
        assert_eq!(normalize_text("中文　测试"), "中文 测试");
    }

    #[test]
    fn decodes_xml_entities_and_single_quoted_attrs() {
        let xml = r#"<hierarchy><node text='A &lt; B &amp;&amp; &quot;C&quot; &#20013;&#x6587;' package='com.ets100.secondary' clickable='TrUe' bounds='[1,2][3,4]' /></hierarchy>"#;
        let nodes = parse_nodes(xml.as_bytes()).unwrap();
        assert_eq!(nodes.len(), 1);
        assert_eq!(nodes[0].text, "A < B && \"C\" 中文");
        assert!(nodes[0].clickable);
    }

    #[test]
    fn keeps_unlabelled_close_buttons_for_java_side() {
        let xml = String::from("<hierarchy>")
            + r#"<node text="" package="com.ets100.secondary" content-desc="关闭" clickable="true" bounds="[800,300][880,380]" />"#
            + r#"<node package="com.ets100.secondary" resource-id="com.ets100.secondary:id/dialog_close" bounds="[0,0][50,50]" />"#
            + r#"<node text="" package="com.ets100.secondary" bounds="[0,400][60,460]" />"#
            + r#"<node text="" content-desc="关闭" package="com.other" bounds="[0,500][60,560]" />"#
            + "</hierarchy>";
        let nodes = parse_nodes(xml.as_bytes()).unwrap();
        assert_eq!(nodes.len(), 2);
        assert!(nodes[0].text.is_empty());
        assert_eq!(nodes[0].resource_id, "com.ets100.secondary:id/dialog_close");
        assert_eq!(nodes[1].content_desc, "关闭");
    }

    #[test]
    fn encodes_compact_binary_format() {
        let encoded = parse_ui_dump(&sample_xml());
        assert_eq!(&encoded[..4], MAGIC);
        assert_eq!(u32::from_le_bytes(encoded[4..8].try_into().unwrap()), 3);
        let first_len = u32::from_le_bytes(encoded[25..29].try_into().unwrap()) as usize;
        assert_eq!(&encoded[29..29 + first_len], b"Hello world");
    }

    #[test]
    fn truncated_or_malformed_dump_returns_empty() {
        let encoded = parse_ui_dump(r#"<hierarchy><node text="cut" package="com.ets100.secondary" bounds="[0,0][10,10]"#);
        assert_eq!(u32::from_le_bytes(encoded[4..8].try_into().unwrap()), 0);

        let overflow = parse_ui_dump(r#"<node text="x" package="com.ets100.secondary" bounds="[0,0][999999999999,10]" />"#);
        assert_eq!(u32::from_le_bytes(overflow[4..8].try_into().unwrap()), 0);
    }

    #[test]
    #[ignore]
    fn perf_probe() {
        let mut xml = String::from(r#"<?xml version="1.0" encoding="UTF-8"?><hierarchy rotation="0">"#);
        for index in 0..1000 {
            xml.push_str(&format!(
                r#"<node index="{index}" text="word {index} &amp; hint" resource-id="com.ets100.secondary:id/option_{index}" class="android.widget.TextView" package="com.ets100.secondary" content-desc="option {index}" checkable="false" checked="false" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[{left},{top}][{right},{bottom}]" />"#,
                left = (index % 4) * 200,
                top = (index / 4) * 80,
                right = (index % 4) * 200 + 180,
                bottom = (index / 4) * 80 + 60,
            ));
        }
        xml.push_str("</hierarchy>");

        let iterations = 200usize;
        let started = std::time::Instant::now();
        for _ in 0..iterations {
            let output = parse_ui_dump(&xml);
            assert_eq!(u32::from_le_bytes(output[4..8].try_into().unwrap()), 1000);
        }
        let elapsed = started.elapsed();
        let total_mb = (xml.len() * iterations) as f64 / (1024.0 * 1024.0);
        println!(
            "perf_probe: {} bytes xml, {} iterations, {:.1} MB/s, {:.2} ms/parse",
            xml.len(),
            iterations,
            total_mb / elapsed.as_secs_f64(),
            elapsed.as_secs_f64() * 1000.0 / iterations as f64
        );
    }
}
