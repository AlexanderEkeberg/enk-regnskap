import { useEffect, useRef, type ReactNode } from 'react'

/** Dialog med nettleserens egen <dialog>: fokus holdes inne, og Escape lukker */
export function Dialog({ title, sub, onClose, children }: { title: string; sub?: ReactNode; onClose: () => void; children: ReactNode }) {
  const ref = useRef<HTMLDialogElement>(null)
  useEffect(() => {
    const el = ref.current
    if (el && !el.open) el.showModal()
    return () => el?.close()
  }, [])
  return (
    <dialog
      ref={ref}
      aria-labelledby="dialog-tittel"
      onCancel={(e) => {
        e.preventDefault()
        onClose()
      }}
      className="m-auto max-h-[calc(100dvh-32px)] w-[min(520px,calc(100vw-32px))] overflow-auto rounded-[20px] border-0 bg-white p-6 text-ink shadow-xl backdrop:bg-ink/40"
    >
      <div className="flex flex-col gap-4">
        <div className="flex flex-col gap-1">
          <h2 id="dialog-tittel" className="m-0 text-lg font-bold">
            {title}
          </h2>
          {sub && <span className="text-[13px] leading-normal text-muted">{sub}</span>}
        </div>
        {children}
      </div>
    </dialog>
  )
}
