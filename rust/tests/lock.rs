//! The engine pin. Nostr Vault and this app must run the same fips wire, and
//! one copy of it: a second `fips-mesh` in the lock means two node types.

const LOCK: &str = include_str!("../Cargo.lock");

#[test]
fn one_fips_in_the_lock() {
    let sources: Vec<_> = LOCK
        .split("[[package]]")
        .filter(|pkg| pkg.contains("\nname = \"fips\"\n") || pkg.contains("\nname = \"fips-mesh\"\n"))
        .filter_map(|pkg| pkg.lines().find(|l| l.starts_with("source = ")))
        .collect();
    assert_eq!(sources.len(), 1, "{sources:#?}");
}

#[test]
fn fips_is_nv_master_22897aa7() {
    let pkg = LOCK
        .split("[[package]]")
        .find(|pkg| pkg.contains("\nname = \"fips-mesh\"\n"))
        .expect("fips-mesh in Cargo.lock");
    assert!(pkg.contains("#22897aa75e1a21c34cfae44d213cee75f1c36952\""), "{pkg}");
}

#[test]
fn no_vault_crates_linked() {
    for gone in ["smoltcp", "web-relay-vault", "fips-tcp", "jni"] {
        assert!(!LOCK.contains(&format!("\nname = \"{gone}\"\n")), "{gone} is still in the lock");
    }
}
