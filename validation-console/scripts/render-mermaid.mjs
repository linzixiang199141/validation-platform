#!/usr/bin/env node

import { mkdir, readFile, writeFile } from 'node:fs/promises'
import { dirname, extname, resolve } from 'node:path'
import { renderMermaidASCII, renderMermaidSVG } from 'beautiful-mermaid'

const usage = `Usage:
  npm run diagram -- <input.mmd> [output.svg|output.txt]

Examples:
  npm run diagram -- examples/flowchart.mmd generated/flowchart.svg
  npm run diagram -- examples/flowchart.mmd generated/flowchart.txt

If output is omitted, the SVG is written next to the input file.`

function fail(message) {
  console.error(`Error: ${message}\n\n${usage}`)
  process.exitCode = 1
}

const [inputArgument, outputArgument, ...extraArguments] = process.argv.slice(2)

if (!inputArgument || inputArgument === '--help' || inputArgument === '-h') {
  if (inputArgument) {
    console.log(usage)
  } else {
    fail('An input .mmd file is required.')
  }
} else if (extraArguments.length > 0) {
  fail('Too many arguments were provided.')
} else {
  const inputPath = resolve(inputArgument)

  if (extname(inputPath).toLowerCase() !== '.mmd') {
    fail('The input file must use the .mmd extension.')
  } else {
    const outputPath = resolve(
      outputArgument ?? inputPath.replace(/\.mmd$/i, '.svg'),
    )
    const outputExtension = extname(outputPath).toLowerCase()

    if (!['.svg', '.txt'].includes(outputExtension)) {
      fail('The output file must use the .svg or .txt extension.')
    } else {
      try {
        const source = await readFile(inputPath, 'utf8')
        const rendered =
          outputExtension === '.svg'
            ? renderMermaidSVG(source)
            : `${renderMermaidASCII(source, { colorMode: 'none' })}\n`

        await mkdir(dirname(outputPath), { recursive: true })
        await writeFile(outputPath, rendered, 'utf8')
        console.log(`Rendered ${inputPath} -> ${outputPath}`)
      } catch (error) {
        const message = error instanceof Error ? error.message : String(error)
        fail(message)
      }
    }
  }
}