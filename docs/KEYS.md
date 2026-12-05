# Router key reference

This document is intentionally conservative. A key name does not prove its meaning, whether it is active, or whether it survives reboot.

**Persistence status:** Unknown unless the app's per-key reboot test reports otherwise. **Write status:** Unverified until command syntax is configured and read-back succeeds.

| Key / family | Meaning | Risk | Persists? | Known to work? |
|---|---|---|---|---|
| `wl2g.public.bandwidth` and `wl2g.lock.bandwidth` | 2.4 GHz width and lock companion | Careful | Unknown | Readable if present; writes unverified |
| `wl2g.public.channel` and `wl2g.lock.channel` | 2.4 GHz channel and lock companion | Careful | Unknown | Writes unverified |
| `wl5g.public.bandwidth` and `wl5g.lock.bandwidth` | 5 GHz width and lock companion | Careful | Unknown | Writes unverified |
| `wl5g.public.channel` and `wl5g.lock.channel` | 5 GHz channel and lock companion | Careful | Unknown | Region and firmware constraints apply |
| `wl[2g/5g].public.beacon`, `.dtim`, `.rts`, `.frag` | Radio timing and thresholds | Careful | Unknown | Unverified |
| `wl[2g/5g].public.wmm`, `.rssi_max`, `.maxclients` | WMM, weak-client cutoff, capacity | Careful | Unknown | Unverified |
| `wl[2g/5g].public.dot11k`, `.dot11v`, `.dot11r` | Roaming assistance settings | Careful | Unknown | Unverified |
| `wl5g.public.txbf`, `wl5g.public.beamformin` | Beamforming settings | Careful | Unknown | Unverified |
| `wl5g.public.dfs*.enable` | DFS band controls | Danger | Unknown | Unverified; regional radar rules apply |
| `wl[2g/5g].ssidN.*` | SSID, enable, hide, isolate, security and credential settings | Careful / secrets | Unknown | Enumerate live |
| `wl[2g/5g].ssidN.wpapsk_psk` | Wi-Fi pre-shared key | Danger / secret | Unknown | Discover live; masked by default |
| `wl[2g/5g].mesh.*`, `mesh.id` | Mesh credentials and identity | Danger / secret | Unknown | All-node coordinated changes required |
| `wl.fastroam.enable`, `wlan.fastroam.enable` | Fast roaming flags | Careful | Unknown | Unverified |
| `wifi.rssi.manage.en` | RSSI management | Careful | Unknown | Unverified |
| `wifi.priority_mode` | Priority mode; enum meaning unknown | Careful | Unknown | Unverified |
| `highdevice_en` | High-density flag; meaning unconfirmed | Careful | Unknown | Unverified |
| `sys.is.pwr.save.mode` | Power-saving flag | Careful | Unknown | Unverified |
| `sys.role`, `sys.mode`, `sys.workmode` | Firmware topology/mode indicators | Danger | Unknown | Learn by cross-node comparison; don't write |
| `sys.led.en`, `sys.sched.led.time` | LED and LED schedule | Safe | Unknown | Unverified |
| `ucloud.en` | Router cloud-client config flag | Careful | Unknown | App makes no cloud calls |
| `adv.upnp.en`, `igmp.enable`, `qos.en` | UPnP, IGMP and QoS flags | Careful | Unknown | Unverified |
| `usb.*` | USB FTP/Samba accounts and services | Careful / secrets | Unknown | Enumerate live |
| `wan1.ppoe.*`, `wan1.l2tp.*`, `wan1.pptp.*`, `vpn.*` | WAN/VPN credentials and parameters | Danger / secrets | Unknown | Enumerate live |
| `adv.virtualser.listN` | Port-forward records; semicolon fields | Careful | Unknown | Defensive parser with raw fallback |
| `dhcps.static.listN` | Static DHCP records; tab-separated enable/MAC/IP | Careful | Unknown | Parser supports observed shape |
| `client.remark.listN` | MAC followed immediately by remark | Safe | Unknown | Parser supports MAC-prefix form |
| `url_filter*`, `app_filter*`, `port_filter*`, `arp_fence*`, `ddos_ip_fence*`, `ip_mac_bind*`, `loadbalance*`, `fastnat*` | Feature flags whose kernel support may be disabled | Careful | Unknown | May do nothing on this firmware |
| Other live keys | Unknown until inspected | User annotation required | Unknown | Read dynamically; type inferred |

## Runtime verification

1. Read `cfm get '.*'` and save an encrypted backup.
2. Inspect `cfm` and `cfm --help`; configure command templates in the syntax detection screen.
3. Preview the diff, write one key, then read it back and record success/failure.
4. Test configured apply commands one at a time; candidates are unverified until tested.
5. For persistence, record changed keys, reboot, reconnect and compare. A failed comparison marks a key volatile so an app-side boot profile can replay it.

No entry is a guarantee for another firmware build.
