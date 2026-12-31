fn main() {
    #[cfg(windows)]
    {
        let mut res = winresource::WindowsResource::new();
        res.set_icon("../assets/portal_keeper.ico");
        res.set("ProductName", "CapyFi");
        res.set("FileDescription", "CapyFi - Auto Captive Portal Reconnect");
        res.set("CompanyName", "aoe1920");
        res.set("LegalCopyright", "© 2027 aoe1920");
        res.compile().expect("failed to embed Windows icon resource");
    }
}
