// The windows on the screen from front to back, with their place and layer: `windows <process name>`
import Cocoa
let all = CGWindowListCopyWindowInfo([.optionOnScreenOnly], kCGNullWindowID) as! [[String: Any]]
for w in all {
  let owner = w["kCGWindowOwnerName"] as? String ?? ""
  if ["Dock", "Window Server", "Control Center", "Finder", "Spotlight", "SystemUIServer", "Notification Center"].contains(owner) { continue }
  let b = w["kCGWindowBounds"] as! [String: Any]
  print(owner, w["kCGWindowLayer"]!, w["kCGWindowNumber"]!, "\(b["X"]!),\(b["Y"]!) \(b["Width"]!)x\(b["Height"]!)", w["kCGWindowName"] as? String ?? "-")
}
