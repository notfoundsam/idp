// People of a made-up company, always the same ones in the same order, so the few users of one product are among the many of another.
const FIRST = 'Anna Boris Chen Dora Emil Fatima George Hana Ivan Julia Kenji Laura Marco Nina Oscar Petra Quentin Rosa Sven Tara Uma Victor Wanda Xenia Yuki'.split(' ')
const LAST = 'Alvarez Bauer Costa Dubois Eriksen Fischer Garcia Hughes Ito Jansen Kovacs Larsen Moreau Novak Okafor Petrov Quinn Rossi Sato Tanaka Ueda Varga Weber Xu Young Zeman'.split(' ')

export const MAX_PEOPLE = FIRST.length * LAST.length

/** [count] people with an address at [domain]. */
export const people = (count, domain) =>
  Array.from({ length: Math.min(count, MAX_PEOPLE) }, (_, index) => {
    const first = FIRST[index % FIRST.length]
    // The next surname in each round, so no name comes twice.
    const last = LAST[((index % FIRST.length) + Math.floor(index / FIRST.length)) % LAST.length]
    return { email: `${first}.${last}@${domain}`.toLowerCase(), name: `${first} ${last}` }
  })
