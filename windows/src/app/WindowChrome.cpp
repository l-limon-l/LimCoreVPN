#include "app/WindowChrome.h"

#include <QWindow>
#include <windows.h>
#include <windowsx.h>
#include <dwmapi.h>

namespace limcore {

namespace {

int frameThickness(HWND hwnd)
{
    const UINT dpi = GetDpiForWindow(hwnd);
    return GetSystemMetricsForDpi(SM_CXSIZEFRAME, dpi) + GetSystemMetricsForDpi(SM_CXPADDEDBORDER, dpi);
}

}  // namespace

void WindowChrome::attach(QWindow *window, bool resizable)
{
    m_window = window;
    m_resizable = resizable;
    m_hwnd = reinterpret_cast<HWND>(window->winId());
    applyStyle();
}

void WindowChrome::setSystemFrame(bool system)
{
    if (m_systemFrame == system) return;
    m_systemFrame = system;
    emit systemFrameChanged();
    if (m_window) applyStyle();
}

void WindowChrome::applyStyle()
{
    HWND hwnd = static_cast<HWND>(m_hwnd);
    if (m_systemFrame) {
        // Qt has given the window its usual styles with the flags; only the DWM sliver goes.
        const MARGINS none{0, 0, 0, 0};
        DwmExtendFrameIntoClientArea(hwnd, &none);
        SetWindowPos(hwnd, nullptr, 0, 0, 0, 0, SWP_FRAMECHANGED | SWP_NOMOVE | SWP_NOSIZE | SWP_NOZORDER | SWP_NOACTIVATE);
        return;
    }
    const bool resizable = m_resizable;
    // A frameless Qt window is a popup; the overlapped styles give back resizing, snapping,
    // the min/max animations and the system menu.
    const LONG_PTR style = GetWindowLongPtrW(hwnd, GWL_STYLE);
    SetWindowLongPtrW(hwnd, GWL_STYLE, (style & ~WS_POPUP) | (resizable ? WS_OVERLAPPEDWINDOW : WS_OVERLAPPEDWINDOW & ~WS_MAXIMIZEBOX));
    // A sliver of DWM frame keeps the shadow (and Windows 11's round corners).
    const MARGINS margins{0, 0, 1, 0};
    DwmExtendFrameIntoClientArea(hwnd, &margins);
    SetWindowPos(hwnd, nullptr, 0, 0, 0, 0, SWP_FRAMECHANGED | SWP_NOMOVE | SWP_NOSIZE | SWP_NOZORDER | SWP_NOACTIVATE);
}

void WindowChrome::minimize()
{
    SendMessageW(static_cast<HWND>(m_hwnd), WM_SYSCOMMAND, SC_MINIMIZE, 0);
}

void WindowChrome::toggleMaximized()
{
    HWND hwnd = static_cast<HWND>(m_hwnd);
    SendMessageW(hwnd, WM_SYSCOMMAND, IsZoomed(hwnd) ? SC_RESTORE : SC_MAXIMIZE, 0);
}

bool WindowChrome::nativeEventFilter(const QByteArray &eventType, void *message, qintptr *result)
{
    if (eventType != "windows_generic_MSG" || !m_hwnd || m_systemFrame) return false;
    MSG *msg = static_cast<MSG *>(message);
    if (msg->hwnd != m_hwnd) return false;
    HWND hwnd = msg->hwnd;

    switch (msg->message) {
    case WM_NCCALCSIZE: {
        if (!msg->wParam) return false;
        // The client area takes the whole window. Maximized, Windows puts the frame past the
        // screen's edges: keep the content inside it.
        if (IsZoomed(hwnd)) {
            auto *params = reinterpret_cast<NCCALCSIZE_PARAMS *>(msg->lParam);
            const int frame = frameThickness(hwnd);
            params->rgrc[0].left += frame;
            params->rgrc[0].top += frame;
            params->rgrc[0].right -= frame;
            params->rgrc[0].bottom -= frame;
        }
        *result = 0;
        return true;
    }
    case WM_NCHITTEST: {
        POINT pt{GET_X_LPARAM(msg->lParam), GET_Y_LPARAM(msg->lParam)};
        ScreenToClient(hwnd, &pt);
        RECT rc;
        GetClientRect(hwnd, &rc);
        const double dpr = m_window->devicePixelRatio();
        const int frame = frameThickness(hwnd);
        if (m_resizable && !IsZoomed(hwnd)) {
            const bool left = pt.x < frame, right = pt.x >= rc.right - frame;
            const bool top = pt.y < frame, bottom = pt.y >= rc.bottom - frame;
            if (top && left) return *result = HTTOPLEFT, true;
            if (top && right) return *result = HTTOPRIGHT, true;
            if (bottom && left) return *result = HTBOTTOMLEFT, true;
            if (bottom && right) return *result = HTBOTTOMRIGHT, true;
            if (left) return *result = HTLEFT, true;
            if (right) return *result = HTRIGHT, true;
            if (bottom) return *result = HTBOTTOM, true;
            // The top edge resizes only a few pixels down, over the buttons too.
            if (pt.y < frame / 2) return *result = HTTOP, true;
        }
        if (pt.y < titleHeight() * dpr && pt.x < rc.right - 3 * buttonWidth() * dpr) return *result = HTCAPTION, true;
        *result = HTCLIENT;
        return true;
    }
    default:
        return false;
    }
}

}  // namespace limcore
