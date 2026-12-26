// 在 Gandi 作品文件区根目录新建 extension.js，粘贴本文件内容并点击“添加到作品”。
// 仍可在 Web 编辑器中拖拽积木、预览并保存 SB3，Java 运行时通过相同的 opcode 执行。
(function (Scratch) {
    'use strict';

    class ExampleExtension {
        getInfo () {
            return {
                id: 'example',
                name: 'Java 示例',
                color1: '#4f5bd5',
                blocks: [
                    {
                        opcode: 'double',
                        blockType: Scratch.BlockType.REPORTER,
                        text: '[VALUE] 的两倍',
                        arguments: {
                            VALUE: {type: Scratch.ArgumentType.NUMBER, defaultValue: 21}
                        }
                    },
                    {
                        opcode: 'move',
                        blockType: Scratch.BlockType.COMMAND,
                        text: 'x 坐标增加 [DX]',
                        arguments: {
                            DX: {type: Scratch.ArgumentType.NUMBER, defaultValue: 5}
                        }
                    },
                    {
                        opcode: 'wait',
                        blockType: Scratch.BlockType.COMMAND,
                        text: '等待 [SECONDS] 秒',
                        arguments: {
                            SECONDS: {type: Scratch.ArgumentType.NUMBER, defaultValue: 0}
                        }
                    }
                ]
            };
        }

        double (args) {
            return Scratch.Cast.toNumber(args.VALUE) * 2;
        }

        move (args, util) {
            util.target.setXY(util.target.x + Scratch.Cast.toNumber(args.DX), util.target.y);
        }

        wait (args, util) {
            if (util.stackTimerNeedsInit()) {
                util.startStackTimer(Math.max(0, Scratch.Cast.toNumber(args.SECONDS)) * 1000);
                util.yield();
            } else if (!util.stackTimerFinished()) {
                util.yield();
            }
        }
    }

    Scratch.extensions.register(new ExampleExtension());
})(Scratch);
