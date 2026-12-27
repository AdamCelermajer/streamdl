use std::net::IpAddr;

/// StreamDL: an address that is not on the internet: this device, the user's own network, or a
/// whole group of devices.
pub(crate) fn is_local(ip: IpAddr) -> bool {
    match ip.to_canonical() {
        IpAddr::V4(ip) => {
            let [a, b, ..] = ip.octets();
            a == 0
                || a >= 224
                || (a == 100 && (64..128).contains(&b))
                || ip.is_loopback()
                || ip.is_private()
                || ip.is_link_local()
        }
        IpAddr::V6(ip) => {
            ip.is_unspecified()
                || ip.is_loopback()
                || ip.is_multicast()
                || ip.is_unique_local()
                || ip.is_unicast_link_local()
        }
    }
}
