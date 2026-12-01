"""Win32 Job Object and atomically contained subprocess creation."""

from __future__ import annotations

import ctypes
import os
import subprocess
from collections.abc import Mapping, Sequence
from ctypes import wintypes
from pathlib import Path
from typing import IO

from camera_inspector.process.pipes import ProcessPipe

_MAX_JOB_MEMBERS = 256

class _StartupInfo(ctypes.Structure):
    _fields_ = [
        ("cb", wintypes.DWORD),
        ("reserved", wintypes.LPWSTR),
        ("desktop", wintypes.LPWSTR),
        ("title", wintypes.LPWSTR),
        ("x", wintypes.DWORD),
        ("y", wintypes.DWORD),
        ("x_size", wintypes.DWORD),
        ("y_size", wintypes.DWORD),
        ("x_chars", wintypes.DWORD),
        ("y_chars", wintypes.DWORD),
        ("fill", wintypes.DWORD),
        ("flags", wintypes.DWORD),
        ("show", wintypes.WORD),
        ("reserved_size", wintypes.WORD),
        ("reserved_bytes", ctypes.c_void_p),
        ("stdin", wintypes.HANDLE),
        ("stdout", wintypes.HANDLE),
        ("stderr", wintypes.HANDLE),
    ]


class _StartupInfoEx(ctypes.Structure):
    _fields_ = [("startup", _StartupInfo), ("attributes", ctypes.c_void_p)]


class _ProcessInformation(ctypes.Structure):
    _fields_ = [
        ("process", wintypes.HANDLE),
        ("thread", wintypes.HANDLE),
        ("pid", wintypes.DWORD),
        ("thread_id", wintypes.DWORD),
    ]


class _BasicLimits(ctypes.Structure):
    _fields_ = [
        ("process_time", ctypes.c_longlong),
        ("job_time", ctypes.c_longlong),
        ("flags", wintypes.DWORD),
        ("min_working_set", ctypes.c_size_t),
        ("max_working_set", ctypes.c_size_t),
        ("active_process_limit", wintypes.DWORD),
        ("affinity", ctypes.c_size_t),
        ("priority", wintypes.DWORD),
        ("scheduling", wintypes.DWORD),
    ]


class _IoCounters(ctypes.Structure):
    _fields_ = [(name, ctypes.c_ulonglong) for name in ("r", "w", "o", "rb", "wb", "ob")]


class _ExtendedLimits(ctypes.Structure):
    _fields_ = [
        ("basic", _BasicLimits),
        ("io", _IoCounters),
        ("process_memory", ctypes.c_size_t),
        ("job_memory", ctypes.c_size_t),
        ("peak_process_memory", ctypes.c_size_t),
        ("peak_job_memory", ctypes.c_size_t),
    ]


class _JobAccounting(ctypes.Structure):
    _fields_ = [
        ("user_time", ctypes.c_longlong),
        ("kernel_time", ctypes.c_longlong),
        ("period_user_time", ctypes.c_longlong),
        ("period_kernel_time", ctypes.c_longlong),
        ("page_faults", wintypes.DWORD),
        ("total_processes", wintypes.DWORD),
        ("active_processes", wintypes.DWORD),
        ("terminated_processes", wintypes.DWORD),
    ]


class _CpuLimit(ctypes.Structure):
    _fields_ = [("flags", wintypes.DWORD), ("rate", wintypes.DWORD)]


class WindowsProcess:
    """Small Win32 binding needed for atomic JOB_LIST, unsupported by Python Popen."""

    def __init__(self, args: Sequence[str], cwd: Path | None, env: Mapping[str, str]) -> None:
        import msvcrt

        self._api = ctypes.WinDLL("kernel32", use_last_error=True)
        signatures = {
            "CreateJobObjectW": ([ctypes.c_void_p, wintypes.LPCWSTR], wintypes.HANDLE),
            "SetInformationJobObject": (
                [wintypes.HANDLE, ctypes.c_int, ctypes.c_void_p, wintypes.DWORD],
                wintypes.BOOL,
            ),
            "QueryInformationJobObject": (
                [wintypes.HANDLE, ctypes.c_int, ctypes.c_void_p, wintypes.DWORD, ctypes.c_void_p],
                wintypes.BOOL,
            ),
            "TerminateJobObject": ([wintypes.HANDLE, wintypes.UINT], wintypes.BOOL),
            "CloseHandle": ([wintypes.HANDLE], wintypes.BOOL),
            "InitializeProcThreadAttributeList": (
                [ctypes.c_void_p, wintypes.DWORD, wintypes.DWORD, ctypes.c_void_p],
                wintypes.BOOL,
            ),
            "UpdateProcThreadAttribute": (
                [
                    ctypes.c_void_p,
                    wintypes.DWORD,
                    ctypes.c_size_t,
                    ctypes.c_void_p,
                    ctypes.c_size_t,
                    ctypes.c_void_p,
                    ctypes.c_void_p,
                ],
                wintypes.BOOL,
            ),
            "DeleteProcThreadAttributeList": ([ctypes.c_void_p], None),
            "CreateProcessW": (
                [
                    wintypes.LPCWSTR,
                    wintypes.LPWSTR,
                    ctypes.c_void_p,
                    ctypes.c_void_p,
                    wintypes.BOOL,
                    wintypes.DWORD,
                    ctypes.c_void_p,
                    wintypes.LPCWSTR,
                    ctypes.c_void_p,
                    ctypes.c_void_p,
                ],
                wintypes.BOOL,
            ),
            "WaitForSingleObject": ([wintypes.HANDLE, wintypes.DWORD], wintypes.DWORD),
            "GetExitCodeProcess": ([wintypes.HANDLE, ctypes.c_void_p], wintypes.BOOL),
            "TerminateProcess": ([wintypes.HANDLE, wintypes.UINT], wintypes.BOOL),
            "OpenProcess": ([wintypes.DWORD, wintypes.BOOL, wintypes.DWORD], wintypes.HANDLE),
            "IsProcessInJob": ([wintypes.HANDLE, wintypes.HANDLE, ctypes.c_void_p], wintypes.BOOL),
        }
        for name, (argtypes, restype) in signatures.items():
            function = getattr(self._api, name)
            function.argtypes = argtypes
            function.restype = restype
        self._job: int | None = None
        self._handle: int | None = None
        self._returncode: int | None = None
        self._members: dict[int, int] = {}
        self._members_complete = True
        descriptors: set[int] = set()
        streams: list[IO[bytes]] = []
        attributes = None
        attributes_ready = False
        try:
            # Anonymous, non-inheritable handle; only this coordinator owns the job lifetime.
            self._job = self._api.CreateJobObjectW(None, None)
            self._check(self._job)
            limits = _ExtendedLimits()
            limits.basic.flags = 0x00002000  # JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE, no breakaway.
            self._check(
                self._api.SetInformationJobObject(
                    self._job, 9, ctypes.byref(limits), ctypes.sizeof(limits)
                )
            )
            pairs = []
            for _ in range(3):
                pair = os.pipe()
                descriptors.update(pair)
                pairs.append(pair)
            stdin_read, stdin_write = pairs[0]
            stdout_read, stdout_write = pairs[1]
            stderr_read, stderr_write = pairs[2]
            inherited = (stdin_read, stdout_write, stderr_write)
            for descriptor in inherited:
                os.set_inheritable(descriptor, True)
            handles = (wintypes.HANDLE * 3)(*(msvcrt.get_osfhandle(fd) for fd in inherited))
            jobs = (wintypes.HANDLE * 1)(self._job)
            size = ctypes.c_size_t()
            self._api.InitializeProcThreadAttributeList(None, 2, 0, ctypes.byref(size))
            attributes = ctypes.create_string_buffer(size.value)
            self._check(
                self._api.InitializeProcThreadAttributeList(attributes, 2, 0, ctypes.byref(size))
            )
            attributes_ready = True
            for attribute, value in ((0x00020002, handles), (0x0002000D, jobs)):
                self._check(
                    self._api.UpdateProcThreadAttribute(
                        attributes,
                        0,
                        attribute,
                        ctypes.byref(value),
                        ctypes.sizeof(value),
                        None,
                        None,
                    )
                )
            startup = _StartupInfoEx()
            startup.startup.cb = ctypes.sizeof(startup)
            startup.startup.flags = 0x00000100 | 0x00000001  # USESTDHANDLES | USESHOWWINDOW.
            startup.startup.show = 0
            startup.startup.stdin, startup.startup.stdout, startup.startup.stderr = handles
            startup.attributes = ctypes.cast(attributes, ctypes.c_void_p)
            information = _ProcessInformation()
            command = ctypes.create_unicode_buffer(subprocess.list2cmdline(args))
            environment = ctypes.create_unicode_buffer(
                "\0".join(f"{key}={value}" for key, value in sorted(env.items())) + "\0"
            )
            self._check(
                self._api.CreateProcessW(
                    args[0],
                    command,
                    None,
                    None,
                    True,
                    0x00080000 | 0x00000400 | 0x08000000,
                    environment,
                    str(cwd) if cwd else None,
                    ctypes.byref(startup),
                    ctypes.byref(information),
                )
            )
            self._handle = information.process
            self.pid = int(information.pid)
            self._api.CloseHandle(information.thread)
            for descriptor, mode in ((stdin_write, "wb"), (stdout_read, "rb"), (stderr_read, "rb")):
                streams.append(ProcessPipe(descriptor, mode))
                descriptors.remove(descriptor)
            self.stdin, self.stdout, self.stderr = streams
        except BaseException:
            for stream in streams:
                stream.close()
            self.close()
            raise
        finally:
            if attributes_ready:
                self._api.DeleteProcThreadAttributeList(attributes)
            for descriptor in descriptors:
                os.close(descriptor)

    @staticmethod
    def _check(value: object) -> None:
        if not value:
            raise OSError(ctypes.get_last_error(), "PROCESS_OS_OPERATION_FAILED")

    def poll(self) -> int | None:
        if self._returncode is None:
            status = self._api.WaitForSingleObject(self._handle, 0)
            if status == 0:
                code = wintypes.DWORD()
                self._check(self._api.GetExitCodeProcess(self._handle, ctypes.byref(code)))
                self._returncode = int(code.value)
            elif status != 258:
                raise OSError("PROCESS_WAIT_FAILED")
        return self._returncode

    def terminate(self) -> None:
        if self.poll() is None:
            result = self._api.TerminateProcess(self._handle, 1)
            if not result and self.poll() is None:
                self._check(result)

    def kill_tree(self) -> None:
        self._check(self._api.TerminateJobObject(self._job, 1))

    def prepare_stop(self) -> None:
        # Job accounting can reach zero just before exiting process handles are signaled.
        # Hold finite member handles so confirmed cleanup waits for their actual exits too.
        for pid, handle in list(self._members.items()):
            if self._api.WaitForSingleObject(handle, 0) == 0:
                self._api.CloseHandle(handle)
                del self._members[pid]
        buffer = ctypes.create_string_buffer(8 + ctypes.sizeof(ctypes.c_size_t) * _MAX_JOB_MEMBERS)
        result = self._api.QueryInformationJobObject(self._job, 3, buffer, len(buffer), None)
        if not result:
            self._members_complete = False
            return
        counts = (wintypes.DWORD * 2).from_buffer(buffer)
        count = int(counts[1])
        if int(counts[0]) > count or count > _MAX_JOB_MEMBERS:
            self._members_complete = False
            return
        pids = (ctypes.c_size_t * count).from_buffer(buffer, 8)
        for pid in pids:
            if pid in self._members:
                continue
            if len(self._members) >= _MAX_JOB_MEMBERS:
                self._members_complete = False
                return
            handle = self._api.OpenProcess(0x00100000 | 0x1000, False, pid)
            if not handle:
                if ctypes.get_last_error() != 87:  # A process already gone has no openable PID.
                    self._members_complete = False
                continue
            belongs = wintypes.BOOL()
            ok = self._api.IsProcessInJob(handle, self._job, ctypes.byref(belongs))
            if ok and belongs.value:
                self._members[int(pid)] = int(handle)
            else:
                if not ok and self._api.WaitForSingleObject(handle, 0) != 0:
                    self._members_complete = False
                self._api.CloseHandle(handle)

    def tree_empty(self) -> bool:
        info = _JobAccounting()
        self._check(
            self._api.QueryInformationJobObject(
                self._job, 1, ctypes.byref(info), ctypes.sizeof(info), None
            )
        )
        return bool(
            self._members_complete
            and info.active_processes == 0
            and all(
                self._api.WaitForSingleObject(handle, 0) == 0 for handle in self._members.values()
            )
        )

    def set_cpu_limit(self, percent: int) -> None:
        limit = _CpuLimit(0x1 | 0x4, percent * 100)  # ENABLE | HARD_CAP, in 1/100 percent.
        self._check(
            self._api.SetInformationJobObject(
                self._job, 15, ctypes.byref(limit), ctypes.sizeof(limit)
            )
        )
        actual = _CpuLimit()
        self._check(
            self._api.QueryInformationJobObject(
                self._job, 15, ctypes.byref(actual), ctypes.sizeof(actual), None
            )
        )
        if actual.flags & 0x5 != 0x5 or actual.rate != limit.rate:
            raise OSError("PROCESS_CPU_LIMIT_NOT_APPLIED")

    def close(self) -> None:
        for handle in self._members.values():
            self._api.CloseHandle(handle)
        self._members.clear()
        if self._job is not None:
            self._api.CloseHandle(self._job)
            self._job = None
        if self._handle is not None:
            self._api.CloseHandle(self._handle)
            self._handle = None
