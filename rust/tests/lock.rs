//! The engine pin: upstream jmcorgan/fips at engine/UPSTREAM plus exactly
//! engine/patches, one copy of it, and the README naming the same commit.

use std::path::Path;
use std::process::Command;

const LOCK: &str = include_str!("../Cargo.lock");
const UPSTREAM: &str = include_str!("../engine/UPSTREAM");
const README: &str = include_str!("../README.md");

fn upstream() -> &'static str {
    let sha = UPSTREAM.trim();
    assert!(sha.len() == 40 && sha.bytes().all(|b| b.is_ascii_hexdigit()), "engine/UPSTREAM: {sha:?}");
    sha
}

fn git(args: &[&str]) -> String {
    let src = Path::new(env!("CARGO_MANIFEST_DIR")).join("engine/src");
    let out = Command::new("git").arg("-C").arg(&src).args(args).output().expect("git");
    assert!(out.status.success(), "git {args:?}: {}", String::from_utf8_lossy(&out.stderr));
    String::from_utf8(out.stdout).unwrap().trim().to_owned()
}

#[test]
fn one_fips_in_the_lock() {
    let n = LOCK.split("[[package]]").filter(|p| p.contains("\nname = \"fips-mesh\"\n") || p.contains("\nname = \"fips\"\n")).count();
    assert_eq!(n, 1);
}

/// engine/src is what fetch.sh makes: the upstream commit, then one commit
/// per patch, nothing else (a stale or hand-edited engine fails here).
#[test]
fn engine_is_upstream_plus_the_patches() {
    let sha = upstream();
    let patches = std::fs::read_dir(Path::new(env!("CARGO_MANIFEST_DIR")).join("engine/patches"))
        .unwrap()
        .filter(|e| e.as_ref().unwrap().path().extension().is_some_and(|x| x == "patch"))
        .count();
    assert_eq!(git(&["rev-list", "--count", &format!("{sha}..HEAD")]), patches.to_string());
    assert_eq!(git(&["rev-list", "--count", &format!("HEAD..{sha}")]), "0", "HEAD is not on top of engine/UPSTREAM");
    assert_eq!(git(&["status", "--porcelain", "--untracked-files=no"]), "", "engine/src has local edits");
}

#[test]
fn readme_names_the_same_upstream_commit() {
    assert!(README.contains(upstream()), "README.md does not name engine/UPSTREAM {}", upstream());
}

#[test]
fn no_vault_crates_linked() {
    for gone in ["smoltcp", "web-relay-vault", "fips-tcp", "jni"] {
        assert!(!LOCK.contains(&format!("\nname = \"{gone}\"\n")), "{gone} is still in the lock");
    }
}
