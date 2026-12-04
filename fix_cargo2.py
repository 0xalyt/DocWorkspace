path = r'C:\Users\garvd\AppData\Roaming\Kilo Desktop\chats\session-L3sG4j\apps\windows\src-tauri\Cargo.toml'
with open(path) as f:
    c = f.read()
old = 'tokio-util = { version = "0.7", features = ["compat", "io"] }'
new = 'tokio-util = { version = "0.7", features = ["compat", "io"] }\ntokio-stream = "0.1"'
if old in c:
    c = c.replace(old,new)
    with open(path,'w') as f:
        f.write(c)
    print('ok')
else:
    print('no')
