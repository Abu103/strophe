//! Tiny local HTTP server for the clue-card web view. It binds loopback on an
//! ephemeral port and serves two titled pages, `/alpha` and `/beta`.

use std::io::{Read, Write};
use std::net::{TcpListener, TcpStream};
use std::thread;

pub struct ClueServer {
    pub base_url: String,
}

impl ClueServer {
    pub fn start() -> Result<Self, String> {
        let listener = TcpListener::bind("127.0.0.1:0").map_err(|e| format!("bind failed: {e}"))?;
        let addr = listener.local_addr().map_err(|e| format!("local_addr failed: {e}"))?;
        thread::spawn(move || {
            for stream in listener.incoming() {
                match stream {
                    Ok(stream) => {
                        // A browser may hold a speculative or parallel
                        // connection open; serve each on its own thread so one
                        // idle socket cannot block the next navigation.
                        thread::spawn(move || {
                            let _ = handle(stream);
                        });
                    }
                    Err(_) => break,
                }
            }
        });
        Ok(Self {
            base_url: format!("http://127.0.0.1:{}", addr.port()),
        })
    }

    pub fn alpha_url(&self) -> String {
        format!("{}/alpha", self.base_url)
    }

    pub fn beta_url(&self) -> String {
        format!("{}/beta", self.base_url)
    }
}

fn handle(mut stream: TcpStream) -> std::io::Result<()> {
    let _ = stream.set_read_timeout(Some(std::time::Duration::from_secs(5)));
    let mut buf = [0u8; 2048];
    let n = stream.read(&mut buf)?;
    let request = String::from_utf8_lossy(&buf[..n]);
    let first_line = request.lines().next().unwrap_or("");
    let path = first_line.split_whitespace().nth(1).unwrap_or("/");
    if path.starts_with("/favicon") {
        let response = "HTTP/1.1 204 No Content\r\nConnection: close\r\nContent-Length: 0\r\n\r\n";
        stream.write_all(response.as_bytes())?;
        return stream.flush();
    }
    let (title, heading) = if path.starts_with("/beta") {
        ("Clue Beta Page", "Beta profile page")
    } else {
        ("Clue Alpha Page", "Alpha profile page")
    };
    let body = format!(
        "<!doctype html><html><head><meta charset=\"utf-8\"><title>{title}</title></head>\
         <body><h1>{heading}</h1><p>Strophe Spike 3 local clue page.</p></body></html>"
    );
    let response = format!(
        "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: {}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n{body}",
        body.len()
    );
    stream.write_all(response.as_bytes())?;
    stream.flush()
}
