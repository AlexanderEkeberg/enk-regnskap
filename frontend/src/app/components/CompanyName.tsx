import { useSession } from '../session'

/** Navnet på innlogget brukers foretak */
export function CompanyName() {
  return <>{useSession().companyName}</>
}
