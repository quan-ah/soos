use std::io::Write;
use std::process::{Command, Stdio};

fn run_cli(input: &str) -> (Option<i32>, String, String) {
    let mut child = Command::new(env!("CARGO_BIN_EXE_soos-cli"))
        .args(["--json", "-"])
        .stdin(Stdio::piped())
        .stdout(Stdio::piped())
        .stderr(Stdio::piped())
        .spawn()
        .expect("failed to spawn soos-cli");
    child
        .stdin
        .as_mut()
        .unwrap()
        .write_all(input.as_bytes())
        .unwrap();
    let out = child.wait_with_output().unwrap();
    (
        out.status.code(),
        String::from_utf8_lossy(&out.stdout).into_owned(),
        String::from_utf8_lossy(&out.stderr).into_owned(),
    )
}

#[test]
fn recursive_and_exponential_calls_error_instead_of_overflowing() {
    let mut chain = String::from("fa0 = \\x. x + 1\n");
    for i in 1..=479 {
        chain.push_str(&format!("fa{i} = \\x. fa{}(x)\n", i - 1));
    }
    chain.push_str("fa479(fa479(fa479(fa479(fa479(fa479(1))))))\n");
    chain.push_str("prev(prev(prev(prev(prev(prev(1))))))\n");

    let cases: &[(&str, &str, &str)] = &[
        (
            "A: parenthesized callee",
            r"(\x. (x)(x))(\x. (x)(x))",
            "too nested",
        ),
        (
            "B: parenthesized arg",
            r"(\x. x((x)))(\x. x((x)))",
            "too nested",
        ),
        (
            "C: failed reassignment",
            "fna = \\x. fnb(x)\nfna = 1 / 0\nfnb = \\x. fna(x)\nfnb(1)",
            "unknown fnb",
        ),
        (
            "D: exponential dup",
            "dup = \\h. \\x. h(h(x))\ndup(dup)(dup)(dup)(\\x. x + 1)(0)",
            "too nested",
        ),
        ("E: prev chain", &chain, "too nested"),
    ];

    for &(name, doc, expected_error) in cases {
        let (code, stdout, stderr) = run_cli(doc);
        assert_eq!(
            code,
            Some(1),
            "{name}: expected exit code 1, got {code:?}, stdout={stdout:?}, stderr={stderr:?}"
        );
        let json: serde_json::Value = serde_json::from_str(&stdout)
            .unwrap_or_else(|e| panic!("{name}: invalid json {stdout:?}: {e}"));
        assert_eq!(json["ok"], false, "{name}: {json}");
        // On slower CPUs (especially in debug builds), the 200 ms wall-clock
        // timeout ("too complex") can interrupt infinite recursion before the
        // stack reaches half of STACK_SIZE ("too nested"). Either way the
        // process must return a clean error instead of overflowing.
        if expected_error == "too nested" {
            assert!(
                matches!(json["error"].as_str(), Some("too nested" | "too complex")),
                "{name}: {json}"
            );
        } else {
            assert_eq!(json["error"], expected_error, "{name}: {json}");
        }
    }
}

#[test]
fn moderate_nested_church_numeral_still_evaluates() {
    let (code, stdout, stderr) = run_cli("dup = \\h. \\x. h(h(x))\ndup(dup)(dup)(\\x. x + 1)(0)");
    assert_eq!(
        code,
        Some(0),
        "expected exit code 0, got {code:?}, stdout={stdout:?}, stderr={stderr:?}"
    );
    let json: serde_json::Value = serde_json::from_str(&stdout).unwrap();
    assert_eq!(json["ok"], true, "{json}");
    assert_eq!(json["result"], "16", "{json}");
}
