#!/usr/bin/env python3
"""Sets the tags of a Project Zomboid Workshop item and changes nothing else.

steamcmd cannot set tags, so this submits a tags-only update through the game's copy of the Steam
API library. Steam must be running, logged in as the item's owner. macOS only.

  set-tags.py <item id> <tag>...     replaces all of the item's tags
"""
import ctypes as C
import os
import sys
import time

APP = 108600
JAVA = os.path.expanduser("~/Library/Application Support/Steam/steamapps/common/ProjectZomboid/"
                          "Project Zomboid.app/Contents/Java")
SUBMIT_ITEM_UPDATE_RESULT = 3404


class Strings(C.Structure):
    _fields_ = [("strings", C.POINTER(C.c_char_p)), ("count", C.c_int32)]


class SubmitResult(C.Structure):
    _fields_ = [("result", C.c_int32), ("needs_agreement", C.c_bool), ("item", C.c_uint64)]


def main():
    if len(sys.argv) < 3 or not sys.argv[1].isdigit():
        sys.exit(__doc__)
    item, tags = int(sys.argv[1]), sys.argv[2:]
    with open(JAVA + "/media/WorkshopTags.txt", encoding="utf-8") as f:
        allowed = [line.strip() for line in f if line.strip()]
    unknown = [t for t in tags if t not in allowed]
    if unknown:
        sys.exit(f"not in the game's WorkshopTags.txt: {unknown}\nallowed: {', '.join(allowed)}")

    os.environ["SteamAppId"] = os.environ["SteamGameId"] = str(APP)
    lib = C.CDLL(JAVA + "/libsteam_api.dylib")

    def fn(name, res, *args):
        f = getattr(lib, name)
        f.restype, f.argtypes = res, args
        return f

    err = C.create_string_buffer(1024)
    if fn("SteamAPI_InitFlat", C.c_int, C.c_char_p)(err) != 0:
        sys.exit("Steam API: " + err.value.decode(errors="replace"))
    try:
        ugc = fn("SteamAPI_SteamUGC_v021", C.c_void_p)()
        utils = fn("SteamAPI_SteamUtils_v010", C.c_void_p)()
        if not ugc or not utils:
            sys.exit("Steam API: no UGC or Utils interface")
        update = fn("SteamAPI_ISteamUGC_StartItemUpdate", C.c_uint64,
                    C.c_void_p, C.c_uint32, C.c_uint64)(ugc, APP, item)
        array = (C.c_char_p * len(tags))(*[t.encode() for t in tags])
        params = Strings(C.cast(array, C.POINTER(C.c_char_p)), len(tags))
        if not fn("SteamAPI_ISteamUGC_SetItemTags", C.c_bool, C.c_void_p, C.c_uint64,
                  C.POINTER(Strings), C.c_bool)(ugc, update, C.byref(params), False):
            sys.exit("SetItemTags refused the tags")
        call = fn("SteamAPI_ISteamUGC_SubmitItemUpdate", C.c_uint64,
                  C.c_void_p, C.c_uint64, C.c_char_p)(ugc, update, None)

        failed = C.c_bool()
        completed = fn("SteamAPI_ISteamUtils_IsAPICallCompleted", C.c_bool,
                       C.c_void_p, C.c_uint64, C.POINTER(C.c_bool))
        deadline = time.time() + 60
        while not completed(utils, call, C.byref(failed)):
            if time.time() > deadline:
                sys.exit("no answer from Steam after 60 s; check the item's page")
            time.sleep(0.1)
        out = SubmitResult()
        got = fn("SteamAPI_ISteamUtils_GetAPICallResult", C.c_bool, C.c_void_p, C.c_uint64, C.c_void_p,
                 C.c_int, C.c_int, C.POINTER(C.c_bool))(
            utils, call, C.byref(out), C.sizeof(out), SUBMIT_ITEM_UPDATE_RESULT, C.byref(failed))
        if not got or failed.value or out.result != 1:
            sys.exit(f"update failed: EResult {out.result} (1 = OK, 15 = access denied)")
        print(f"item {item}: tags set to {', '.join(tags)}")
        if out.needs_agreement:
            print("Steam says you must accept the Workshop legal agreement on the item's page")
    finally:
        fn("SteamAPI_Shutdown", None)()


main()
