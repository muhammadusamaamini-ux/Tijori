// TijoriHello.exe: asks Windows Hello (fingerprint, face or PIN) "is this really you?" for Tijori.
//
//   TijoriHello.exe check                 prints Windows Hello availability (0 = ready)
//   TijoriHello.exe verify <hwnd> <text>  shows the Windows Hello prompt over Tijori's window,
//                                         prints the result (0 = verified, 6 = cancelled)
//
// It never sees or stores any password. Tijori's vault key stays with the Tijori app,
// locked by Windows to this Windows account, and is only released when this prints 0.
//
// Written with plain Windows calls (no extra libraries) so it builds with the C# compiler
// that ships with Windows and runs on any Windows 10 or 11 PC.
using System;
using System.Runtime.InteropServices;
using System.Threading;

static class TijoriHello
{
    // ---- Windows Runtime basics (combase.dll) ----
    [DllImport("combase.dll")] static extern int RoInitialize(int initType);
    [DllImport("combase.dll", CharSet = CharSet.Unicode)] static extern int WindowsCreateString(string s, int length, out IntPtr hstring);
    [DllImport("combase.dll")] static extern int WindowsDeleteString(IntPtr hstring);
    [DllImport("combase.dll")] static extern int RoGetActivationFactory(IntPtr classId, ref Guid iid, out IntPtr factory);

    const string ClassName = "Windows.Security.Credentials.UI.UserConsentVerifier";
    static Guid IID_Statics = new Guid("AF4F3F91-564C-4DDC-B8B5-973447627C65");   // IUserConsentVerifierStatics
    static Guid IID_Interop = new Guid("39E050C3-4E74-441A-8DC0-B81104DF949C");   // IUserConsentVerifierInterop
    static Guid IID_AsyncInfo = new Guid("00000036-0000-0000-C000-000000000046"); // IAsyncInfo
    // IAsyncOperation<UserConsentVerificationResult>
    static Guid IID_OpResult = new Guid("FD596FFD-2318-558F-9DBE-D21DF43764A5");

    // ---- calling methods by their position in the object's method table ----
    // IInspectable: 0 QueryInterface, 1 AddRef, 2 Release, 3-5 IInspectable, then the interface's own methods from 6.
    [UnmanagedFunctionPointer(CallingConvention.StdCall)] delegate int QI(IntPtr self, ref Guid iid, out IntPtr obj);
    [UnmanagedFunctionPointer(CallingConvention.StdCall)] delegate int Rel(IntPtr self);
    [UnmanagedFunctionPointer(CallingConvention.StdCall)] delegate int OutPtr(IntPtr self, out IntPtr result);
    [UnmanagedFunctionPointer(CallingConvention.StdCall)] delegate int OutInt(IntPtr self, out int result);
    [UnmanagedFunctionPointer(CallingConvention.StdCall)] delegate int ForWindow(IntPtr self, IntPtr hwnd, IntPtr message, ref Guid riid, out IntPtr op);

    static T Method<T>(IntPtr obj, int slot) where T : class
    {
        IntPtr vtable = Marshal.ReadIntPtr(obj);
        IntPtr fn = Marshal.ReadIntPtr(vtable, slot * IntPtr.Size);
        return (T)(object)Marshal.GetDelegateForFunctionPointer(fn, typeof(T));
    }

    static void Release(IntPtr obj)
    {
        if (obj != IntPtr.Zero) Method<Rel>(obj, 2)(obj);
    }

    static void Check(int hr)
    {
        if (hr < 0) throw new COMException("Windows error", hr);
    }

    static IntPtr Factory(Guid iid)
    {
        IntPtr name;
        Check(WindowsCreateString(ClassName, ClassName.Length, out name));
        try
        {
            IntPtr f;
            Check(RoGetActivationFactory(name, ref iid, out f));
            return f;
        }
        finally { WindowsDeleteString(name); }
    }

    /// Waits for an IAsyncOperation<enum> to finish and returns its enum value.
    static int Wait(IntPtr op)
    {
        IntPtr info;
        Check(Method<QI>(op, 0)(op, ref IID_AsyncInfo, out info));
        try
        {
            // IAsyncInfo: 6 Id, 7 Status, 8 ErrorCode, 9 Cancel, 10 Close. Status: 0 started, 1 done, 2 cancelled, 3 error.
            int status = 0;
            for (int i = 0; i < 6000; i++)   // up to 10 minutes
            {
                Check(Method<OutInt>(info, 7)(info, out status));
                if (status != 0) break;
                Thread.Sleep(100);
            }
            if (status == 2) return 6;            // treat as cancelled
            if (status != 1) return 99;
            int result;
            // IAsyncOperation<T>: 6 put_Completed, 7 get_Completed, 8 GetResults
            Check(Method<OutInt>(op, 8)(op, out result));
            return result;
        }
        finally { Release(info); }
    }

    static int CheckAvailability()
    {
        IntPtr statics = Factory(IID_Statics);
        try
        {
            IntPtr op;
            // IUserConsentVerifierStatics: 6 CheckAvailabilityAsync, 7 RequestVerificationAsync
            Check(Method<OutPtr>(statics, 6)(statics, out op));
            try { return Wait(op); } finally { Release(op); }
        }
        finally { Release(statics); }
    }

    static int Verify(IntPtr hwnd, string text)
    {
        IntPtr interop = Factory(IID_Interop);
        IntPtr msg;
        Check(WindowsCreateString(text, text.Length, out msg));
        try
        {
            IntPtr op;
            // IUserConsentVerifierInterop: 6 RequestVerificationForWindowAsync(hwnd, message, riid, out op)
            Check(Method<ForWindow>(interop, 6)(interop, hwnd, msg, ref IID_OpResult, out op));
            try { return Wait(op); } finally { Release(op); }
        }
        finally
        {
            WindowsDeleteString(msg);
            Release(interop);
        }
    }

    [MTAThread]
    static int Main(string[] args)
    {
        int result;
        try
        {
            RoInitialize(1);   // multi-threaded: we only wait for Windows' answer, the prompt is drawn by Windows
            if (args.Length >= 1 && args[0] == "check")
            {
                result = CheckAvailability();
            }
            else if (args.Length >= 3 && args[0] == "verify")
            {
                IntPtr hwnd = new IntPtr(long.Parse(args[1]));
                result = Verify(hwnd, args[2]);
            }
            else
            {
                result = 98;
            }
        }
        catch (Exception)
        {
            result = 97;
        }
        Console.Out.Write(result.ToString());
        Console.Out.Flush();
        return 0;
    }
}
