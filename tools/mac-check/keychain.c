// What macOS does with a login keychain item when the program that made it changes (ad-hoc signature).
#include <Security/Security.h>
#include <stdio.h>
#include <string.h>
static CFMutableDictionaryRef match(const char *a) {
  CFMutableDictionaryRef d = CFDictionaryCreateMutable(0, 0, &kCFTypeDictionaryKeyCallBacks, &kCFTypeDictionaryValueCallBacks);
  CFDictionarySetValue(d, kSecClass, kSecClassGenericPassword);
  CFDictionarySetValue(d, kSecAttrService, CFSTR("mac-check"));
  CFDictionarySetValue(d, kSecAttrAccount, CFStringCreateWithCString(0, a, kCFStringEncodingUTF8));
  return d;
}
int main(int n, char **v) {
  SecKeychainSetUserInteractionAllowed(false);
  const char *what = v[1], *mode = v[2];
  CFMutableDictionaryRef d = match(mode);
  OSStatus s = -1;
  if (!strcmp(what, "add")) {
    CFDictionarySetValue(d, kSecValueData, CFDataCreate(0, (const UInt8 *)"secret", 6));
    if (!strcmp(mode, "any")) {
      SecAccessRef access; s = SecAccessCreate(CFSTR("mac-check"), NULL, &access); if (s) printf("access %d\n", s);
      CFArrayRef acls = SecAccessCopyMatchingACLList(access, kSecACLAuthorizationDecrypt);
      for (CFIndex i = 0; i < CFArrayGetCount(acls); i++) { s = SecACLSetContents((SecACLRef)CFArrayGetValueAtIndex(acls, i), NULL, CFSTR("mac-check"), 0); if (s) printf("acl %d\n", s); }
      CFDictionarySetValue(d, kSecAttrAccess, access);
    }
    s = SecItemAdd(d, NULL);
  } else if (!strcmp(what, "read")) {
    CFDictionarySetValue(d, kSecReturnData, kCFBooleanTrue); CFTypeRef r = 0; s = SecItemCopyMatching(d, &r);
  } else if (!strcmp(what, "update")) {
    CFMutableDictionaryRef c = CFDictionaryCreateMutable(0, 0, &kCFTypeDictionaryKeyCallBacks, &kCFTypeDictionaryValueCallBacks);
    CFDictionarySetValue(c, kSecValueData, CFDataCreate(0, (const UInt8 *)"other!", 6)); s = SecItemUpdate(d, c);
  } else if (!strcmp(what, "delete")) s = SecItemDelete(d);
  printf("%s %s %s: %d\n", VERSION, what, mode, (int)s);
  return 0;
}
