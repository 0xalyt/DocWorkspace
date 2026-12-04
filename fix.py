path = r'C:\Users\garvd\AppData\Roaming\Kilo Desktop\chats\session-L3sG4j\apps\windows\src-tauri\src\server.rs'
with open(path, 'rb') as f:
    data = f.read()
data = data.replace(b'\\"', b'"')
with open(path, 'wb') as f:
    f.write(data)
