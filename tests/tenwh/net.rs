// Linux driver. Compiled into a disposable test binary alongside the existing net module.
use crate::net::Net;
use std::{hint::black_box, io::{Read, Write}, net::TcpListener, time::{Duration, Instant}};
use tinydroid_core::vfs::SELF;

fn cpu() -> i64 {
    let mut t = libc::timespec { tv_sec: 0, tv_nsec: 0 };
    assert_eq!(unsafe { libc::clock_gettime(libc::CLOCK_THREAD_CPUTIME_ID, &mut t) }, 0);
    t.tv_sec * 1_000_000_000 + t.tv_nsec
}
fn repeat(s: &str, n: usize, mut f: impl FnMut()) {
    for rep in 0..=7 {
        let w = Instant::now();
        let t = cpu();
        for _ in 0..n { f(); }
        let cost = cpu() - t;
        if rep != 0 { println!("WHNET {s} {rep} {n} {cost} {}", w.elapsed().as_nanos()); }
    }
}
fn exchange(server: &TcpListener, head: &[u8], gap: u64, lost: bool) {
    let port = server.local_addr().unwrap().port();
    let mut net = Net::new(true, Some(format!("127.0.0.1:{port}")));
    let h = net.socket(1).unwrap();
    let ip = net.resolve("local.test").unwrap().remove(0);
    let start = Instant::now();
    assert_eq!(net.connect(h, &ip, 80), Err(115));
    let (mut peer, _) = server.accept().unwrap();
    peer.set_nodelay(true).unwrap();
    peer.set_read_timeout(Some(Duration::from_secs(3))).unwrap();
    assert_eq!(net.poll(h), 0);
    let exp = b"CONNECT local.test:80 HTTP/1.1\r\nHost: local.test:80\r\n\r\n";
    let mut buf = [0; 128];
    peer.read_exact(&mut buf[..exp.len()]).unwrap();
    assert_eq!(&buf[..exp.len()], exp);
    let payload = b"first application bytes\r\n\r\n";
    let mut data = head.to_vec();
    if lost { data.pop(); } else { data.extend(payload); }
    let cut = if gap == 0 { 0 } else { head.len() - 2 };
    if cut > 0 {
        peer.write_all(&data[..cut]).unwrap();
        assert_eq!(net.poll(h), 0);
        std::thread::sleep(Duration::from_millis(gap));
    }
    peer.write_all(&data[cut..]).unwrap();
    if lost { peer.shutdown(std::net::Shutdown::Write).unwrap(); }
    while net.poll(h) == 0 { assert!(start.elapsed() < Duration::from_secs(5)); std::thread::yield_now(); }
    if lost { assert_eq!(net.error(h), 104); }
    else {
        assert_eq!(net.error(h), 0);
        let mut at = 0;
        while at < payload.len() {
            assert!(start.elapsed() < Duration::from_secs(5));
            match net.recv(h, &mut buf[at..], false) {
                Ok((0, _)) => panic!("early EOF"),
                Ok((k, _)) => at += k,
                Err(11) => std::thread::yield_now(),
                Err(e) => panic!("receive {e}"),
            }
        }
        assert_eq!(&buf[..at], payload);
    }
    net.close(h);
}
#[test]
fn measure() {
    let server = TcpListener::bind((std::net::Ipv4Addr::LOCALHOST, 0)).unwrap();
    for size in [39, 160, 1024, 4096, 8192] {
        let mut h = b"HTTP/1.1 200 Connection established".to_vec();
        if size > 39 { h.extend(b"\r\nX-Test: "); h.resize(size - 4, b'x'); }
        h.extend(b"\r\n\r\n");
        assert_eq!(h.len(), size);
        exchange(&server, &h, 15, true);
        exchange(&server, &h, 0, false);
        repeat(&format!("tcp-{size}"), 16, || exchange(&server, &h, 0, false));
        if size == 160 || size == 4096 {
            repeat(&format!("gap-{size}"), 1, || exchange(&server, &h, 125, false));
        }
    }
    for size in [64, 1400, 60_000] {
        let mut net = Net::new(false, None);
        let s = net.socket(2).unwrap();
        let r = net.socket(2).unwrap();
        net.bind(r, &SELF, 7000).unwrap();
        let data = vec![87; size];
        let mut buf = vec![0; size];
        assert_eq!(net.send(s, &data, Some((&SELF, 7000))), Ok(size));
        repeat(&format!("peek-{size}"), 10_000, || {
            assert_eq!(net.recv(r, black_box(&mut buf[..1]), true).unwrap().0, 1);
            assert_eq!(buf[0], 87);
        });
        assert_eq!(net.recv(r, &mut buf, false).unwrap().0, size);
        assert_eq!(buf, data);
        repeat(&format!("cycle-{size}"), 2_000, || {
            assert_eq!(net.send(s, &data, Some((&SELF, 7000))), Ok(size));
            assert_eq!(net.recv(r, &mut buf[..1], true).unwrap().0, 1);
            assert_eq!(net.recv(r, black_box(&mut buf), false).unwrap().0, size);
        });
        assert_eq!(buf, data);
        net.close(r);
        net.close(s);
    }
    for count in [4, 1000, 5000] {
        for varied in [false, true] {
            let names: Vec<_> = (0..count).map(|i| if varied { format!("{}-{i}.example.test", "n".repeat(i % 27)) } else { format!("assets-{i:06}.example.test") }).collect();
            let mut net = Net::new(true, Some("127.0.0.1:8000".into()));
            let answers: Vec<_> = names.iter().map(|n| net.resolve(n).unwrap()).collect();
            let mut i = 0;
            repeat(&format!("names-{count}-{varied}"), 5000, || {
                assert_eq!(net.resolve(black_box(&names[i])).unwrap(), answers[i]);
                i = (i + 17) % count;
            });
            net.on = false;
            assert_eq!(net.resolve(&names[i]), Err(2));
            net.on = true;
            assert_eq!(net.resolve(&names[i]).unwrap(), answers[i]);
        }
    }
}
